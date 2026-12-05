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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.MetricMigrationSqlFixture.currentConnectionType;
import static org.openmetadata.it.tests.MetricMigrationSqlFixture.readMigrationScripts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.FeedDAOs;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Runs the 2.2.0 statements that add the class columns of generated test cases and of the tasks
 * that propose one, on tables that already hold 20,000 rows each, then reads each of the four
 * lookups and counts the rows the database reads for it. Drops the columns first, so the rows are
 * the ones a database written before the migration holds, and restores them at the end.
 */
@Isolated("drops and adds the lookup columns of two tables that every test shares")
class GeneratedLookupIndexMigrationIT {
  private static final int ROWS = 20_000;
  private static final int CLASSES = 20;
  private static final int GENERATED_PER_CLASS = 10;
  private static final String PREFIX = "gli-";
  private static final String MARKER = "generatedbyclassid";
  private static final String TEST_CASE = "test_case";
  private static final String TASK = "task_entity";

  @Test
  void eachLookupReadsRowsInProportionToItsAnswerOnceTheMigrationRanOverExistingRows()
      throws Exception {
    final ConnectionType engine = currentConnectionType();
    final List<String> migration = lookupMigration(engine);
    final Jdbi jdbi = TestSuiteBootstrap.getJdbi();
    final List<String> classes = classIds();
    final AtomicReference<Planted> planted = new AtomicReference<>();
    final String shapeClass = UUID.randomUUID().toString();
    final List<Shape> shapes = shapes(shapeClass);
    final List<String> earlyTasks = new ArrayList<>();
    final List<String> earlyTests = new ArrayList<>();
    final List<String> lateTasks = new ArrayList<>();
    final List<String> lateTests = new ArrayList<>();
    try {
      jdbi.useHandle(handle -> dropLookupColumns(handle, engine));
      jdbi.useHandle(handle -> planted.set(insertRows(handle, engine, classes)));
      jdbi.useHandle(
          handle -> insertShapesBeforeTheMigration(handle, engine, shapes, earlyTasks, earlyTests));
      jdbi.useHandle(handle -> migration.forEach(handle::execute));
      jdbi.useHandle(handle -> migration.forEach(handle::execute));
      jdbi.useHandle(handle -> insertShapesThroughTheDaos(handle, shapes, lateTasks, lateTests));
      jdbi.useHandle(handle -> analyze(handle, engine));

      assertAllLookups(jdbi, engine, planted.get(), classes.get(3));
      jdbi.useHandle(
          handle -> {
            assertShapeColumns(
                handle, shapes, earlyTasks, earlyTests, "written before the migration");
            assertShapeColumns(handle, shapes, lateTasks, lateTests, "written through the DAOs");
          });
      assertShapeLookups(
          jdbi, engine, shapes, shapeClass, earlyTasks, earlyTests, lateTasks, lateTests);
    } finally {
      jdbi.useHandle(
          handle -> deleteRows(handle, allOf(earlyTasks, lateTasks), allOf(earlyTests, lateTests)));
      jdbi.useHandle(handle -> migration.forEach(handle::execute));
    }
  }

  private static void assertAllLookups(
      final Jdbi jdbi, final ConnectionType engine, final Planted planted, final String clazz) {
    final Read testsOfClass =
        measure(jdbi, engine, TEST_CASE, h -> testDao(h).findGeneratedIdsOfClass(clazz));
    assertEquals(planted.tests().get(clazz), Set.copyOf(testsOfClass.ids()), "tests of one class");
    assertBounded(testsOfClass, "generated tests of one class");

    final Read allTests = measure(jdbi, engine, TEST_CASE, h -> testDao(h).findGeneratedIds());
    assertTrue(allTests.ids().containsAll(union(planted.tests())), "every generated test");
    assertBounded(allTests, "all generated tests");

    final Read tasksOfClass =
        measure(jdbi, engine, TASK, h -> taskDao(h).findTestCaseSuggestionIdsOfClass(clazz));
    assertEquals(planted.tasks().get(clazz), Set.copyOf(tasksOfClass.ids()), "tasks of one class");
    assertBounded(tasksOfClass, "tasks of one class");

    final Read allTasks = measure(jdbi, engine, TASK, h -> taskDao(h).findTestCaseSuggestionIds());
    assertTrue(allTasks.ids().containsAll(union(planted.tasks())), "every test case task");
    assertTrue(
        Collections.disjoint(allTasks.ids(), planted.imitators()),
        "a task that proposes a description is not a test case task");
    assertBounded(allTasks, "all test case tasks");
  }

  private static Set<String> union(final Map<String, Set<String>> byClass) {
    final Set<String> all = new HashSet<>();
    byClass.values().forEach(all::addAll);
    return all;
  }

  private static void assertBounded(final Read read, final String what) {
    assertEquals(0, read.scans(), what + " scans the table");
    assertTrue(
        read.rowsRead() <= 2L * read.ids().size() + 10,
        what + " read " + read.rowsRead() + " rows for " + read.ids().size() + " answers");
  }

  private static TimeSeriesDAOs.TestCaseDAO testDao(final Handle handle) {
    return handle.attach(TimeSeriesDAOs.TestCaseDAO.class);
  }

  private static FeedDAOs.TaskDAO taskDao(final Handle handle) {
    return handle.attach(FeedDAOs.TaskDAO.class);
  }

  // ---- what the database counted --------------------------------------------------------------

  private record Read(List<String> ids, long rowsRead, long scans) {}

  private static Read measure(
      final Jdbi jdbi,
      final ConnectionType engine,
      final String table,
      final Function<Handle, List<String>> lookup) {
    return jdbi.inTransaction(
        handle -> {
          final long[] before = counters(handle, engine, table);
          final List<String> ids = lookup.apply(handle);
          final long[] after = counters(handle, engine, table);
          return new Read(ids, after[0] - before[0], after[1] - before[1]);
        });
  }

  /** Rows read so far in this transaction or session, and the table scans among them. */
  private static long[] counters(
      final Handle handle, final ConnectionType engine, final String table) {
    return engine == ConnectionType.MYSQL ? mysqlCounters(handle) : postgresCounters(handle, table);
  }

  private static long[] mysqlCounters(final Handle handle) {
    final Map<String, Long> status = new HashMap<>();
    handle
        .createQuery("SHOW SESSION STATUS LIKE 'Handler_read%'")
        .map((rs, ctx) -> Map.entry(rs.getString(1), rs.getLong(2)))
        .forEach(entry -> status.put(entry.getKey(), entry.getValue()));
    final long scans = status.get("Handler_read_rnd_next");
    final long indexed = status.get("Handler_read_next") + status.get("Handler_read_key");
    return new long[] {scans + indexed + status.get("Handler_read_rnd"), scans};
  }

  private static long[] postgresCounters(final Handle handle, final String table) {
    final long[] counted =
        handle
            .createQuery(
                "SELECT seq_scan, seq_tup_read + idx_tup_fetch FROM pg_stat_xact_user_tables "
                    + "WHERE relname = :table")
            .bind("table", table)
            .map((rs, ctx) -> new long[] {rs.getLong(2), rs.getLong(1)})
            .findOne()
            .orElse(new long[] {0, 0});
    return counted;
  }

  // ---- rows a column cannot read ---------------------------------------------------------------

  /** A proposal or test case shape, and the class the columns must read from it, or null. */
  private record Shape(String name, String proposal, String testClass, String expected) {}

  private static List<Shape> shapes(final String clazz) {
    final String longId = "y".repeat(40);
    return List.of(
        new Shape("valid", proposalOf(clazz, "q"), clazz, clazz),
        new Shape("nul-escape", proposalOf(clazz, "q\\u0000"), clazz, clazz),
        new Shape("not-json", "this is not json", null, null),
        new Shape("long-id", proposalOf(longId, "q"), longId, null));
  }

  private static String proposalOf(final String clazz, final String note) {
    return "{\"note\":\"" + note + "\",\"generatedBy\":{\"class\":{\"id\":\"" + clazz + "\"}}}";
  }

  private static void insertShapesBeforeTheMigration(
      final Handle handle,
      final ConnectionType engine,
      final List<Shape> shapes,
      final List<String> taskIds,
      final List<String> testIds) {
    final String cast = engine == ConnectionType.MYSQL ? ":json" : "CAST(:json AS jsonb)";
    for (final Shape shape : shapes) {
      final String taskId = UUID.randomUUID().toString();
      handle
          .createUpdate(
              "INSERT INTO task_entity (id, json, fqnHash) VALUES (:id, " + cast + ", :hash)")
          .bind("id", taskId)
          .bind("json", shapeTaskJson(taskId, shape))
          .bind("hash", PREFIX + "early-k-" + shape.name())
          .execute();
      taskIds.add(taskId);
      final String testId = UUID.randomUUID().toString();
      handle
          .createUpdate("INSERT INTO test_case (json, fqnHash) VALUES (" + cast + ", :hash)")
          .bind("json", shapeTestJson(testId, shape))
          .bind("hash", PREFIX + "early-t-" + shape.name())
          .execute();
      testIds.add(testId);
    }
  }

  private static void insertShapesThroughTheDaos(
      final Handle handle,
      final List<Shape> shapes,
      final List<String> taskIds,
      final List<String> testIds) {
    final FeedDAOs.TaskDAO tasks = taskDao(handle);
    final TimeSeriesDAOs.TestCaseDAO tests = testDao(handle);
    for (final Shape shape : shapes) {
      final String taskId = UUID.randomUUID().toString();
      tasks.insert(
          tasks.getTableName(),
          tasks.getNameHashColumn(),
          PREFIX + "late-k-" + shape.name(),
          shapeTaskJson(taskId, shape));
      taskIds.add(taskId);
      final String testId = UUID.randomUUID().toString();
      tests.insert(
          tests.getTableName(),
          tests.getNameHashColumn(),
          PREFIX + "late-t-" + shape.name(),
          shapeTestJson(testId, shape));
      testIds.add(testId);
    }
  }

  private static String shapeTaskJson(final String id, final Shape shape) {
    final Map<String, Object> task = new LinkedHashMap<>();
    task.put("id", id);
    task.put("taskId", "GLI-" + shape.name());
    task.put("name", PREFIX + "shape-" + shape.name());
    task.put("category", "MetadataUpdate");
    task.put("type", "Suggestion");
    task.put("status", "Open");
    task.put("createdAt", 1L);
    task.put("updatedAt", 1L);
    task.put(
        "payload",
        Map.of(
            "suggestionType", "TestCase",
            "fieldPath", "testCases",
            "suggestedValue", shape.proposal()));
    return JsonUtils.pojoToJson(task);
  }

  private static String shapeTestJson(final String id, final Shape shape) {
    return testCaseJson(id, 0, shape.testClass())
        .replace("gli.db.schema.t0", "gli.db.schema." + shape.name());
  }

  /** Reads the generated columns of the rows of each shape, which are in the order of the shapes. */
  private static void assertShapeColumns(
      final Handle handle,
      final List<Shape> shapes,
      final List<String> taskIds,
      final List<String> testIds,
      final String when) {
    for (int index = 0; index < shapes.size(); index++) {
      final Shape shape = shapes.get(index);
      assertEquals(
          shape.expected(),
          column(
              handle, "SELECT testCaseClassId FROM task_entity WHERE id = ?", taskIds.get(index)),
          "task of shape " + shape.name() + " " + when);
      assertEquals(
          readableClass(shape.testClass()),
          column(
              handle, "SELECT generatedByClassId FROM test_case WHERE id = ?", testIds.get(index)),
          "test case of shape " + shape.name() + " " + when);
    }
  }

  private static List<String> allOf(final List<String> first, final List<String> second) {
    final List<String> both = new ArrayList<>(first);
    both.addAll(second);
    return both;
  }

  private static String readableClass(final String clazz) {
    return clazz != null && clazz.length() == 36 ? clazz : null;
  }

  private static String column(final Handle handle, final String sql, final String id) {
    return handle.createQuery(sql).bind(0, id).mapTo(String.class).one();
  }

  /** The lookups find the rows of the readable shapes, written either way, and read an index. */
  private static void assertShapeLookups(
      final Jdbi jdbi,
      final ConnectionType engine,
      final List<Shape> shapes,
      final String clazz,
      final List<String> earlyTasks,
      final List<String> earlyTests,
      final List<String> lateTasks,
      final List<String> lateTests) {
    final Set<String> tasks = new HashSet<>();
    final Set<String> tests = new HashSet<>();
    for (int index = 0; index < shapes.size(); index++) {
      if (shapes.get(index).expected() != null) {
        tasks.add(earlyTasks.get(index));
        tasks.add(lateTasks.get(index));
      }
      if (readableClass(shapes.get(index).testClass()) != null) {
        tests.add(earlyTests.get(index));
        tests.add(lateTests.get(index));
      }
    }
    final Read tasksOfClass =
        measure(jdbi, engine, TASK, h -> taskDao(h).findTestCaseSuggestionIdsOfClass(clazz));
    assertEquals(tasks, Set.copyOf(tasksOfClass.ids()), "tasks of the class that shapes name");
    assertBounded(tasksOfClass, "tasks of the class that shapes name");
    final Read testsOfClass =
        measure(jdbi, engine, TEST_CASE, h -> testDao(h).findGeneratedIdsOfClass(clazz));
    assertEquals(tests, Set.copyOf(testsOfClass.ids()), "tests of the class that shapes name");
    assertBounded(testsOfClass, "tests of the class that shapes name");
  }

  // ---- the migration and the rows it runs over ------------------------------------------------

  /** Every statement of the 2.2.0 file, as the migration runs them. */
  private static List<String> lookupMigration(final ConnectionType engine) throws Exception {
    final List<String> all = readMigrationScripts(engine, "2.2.0").schemaStatements();
    assertTrue(
        all.stream().anyMatch(sql -> sql.toLowerCase(Locale.ROOT).contains(MARKER)),
        "no 2.2.0 statement adds the generated test class column");
    return all;
  }

  private static void dropLookupColumns(final Handle handle, final ConnectionType engine) {
    if (engine == ConnectionType.MYSQL) {
      handle.execute(
          "ALTER TABLE test_case DROP INDEX idx_test_case_generated_by_class, "
              + "DROP COLUMN generatedByClassId");
      handle.execute(
          "ALTER TABLE task_entity DROP INDEX idx_task_test_case_class, "
              + "DROP COLUMN testCaseClassId");
    } else {
      handle.execute("DROP INDEX IF EXISTS idx_test_case_generated_by_class");
      handle.execute("ALTER TABLE test_case DROP COLUMN IF EXISTS generatedbyclassid");
      handle.execute("DROP INDEX IF EXISTS idx_task_test_case_class");
      handle.execute("ALTER TABLE task_entity DROP COLUMN IF EXISTS testcaseclassid");
    }
  }

  private static void analyze(final Handle handle, final ConnectionType engine) {
    if (engine == ConnectionType.MYSQL) {
      handle.createQuery("ANALYZE TABLE test_case, task_entity").mapToMap().list();
    } else {
      handle.execute("ANALYZE test_case");
      handle.execute("ANALYZE task_entity");
    }
  }

  private static void deleteRows(
      final Handle handle, final List<String> taskIds, final List<String> testIds) {
    handle.execute("DELETE FROM test_case WHERE fqnHash LIKE '" + PREFIX + "%'");
    handle.execute("DELETE FROM task_entity WHERE fqnHash LIKE '" + PREFIX + "%'");
    taskIds.forEach(id -> handle.execute("DELETE FROM task_entity WHERE id = ?", id));
    testIds.forEach(id -> handle.execute("DELETE FROM test_case WHERE id = ?", id));
  }

  private static List<String> classIds() {
    final List<String> classes = new ArrayList<>();
    for (int index = 0; index < CLASSES; index++) {
      classes.add(UUID.randomUUID().toString());
    }
    return classes;
  }

  /**
   * Fills each table with {@link #ROWS} rows. Of the test cases, {@link #GENERATED_PER_CLASS} per
   * class carry a generating class. Of the tasks, the same number per class propose a test case,
   * and as many more propose another change with the same JSON in their value, which no lookup may
   * return.
   */
  private static Planted insertRows(
      final Handle handle, final ConnectionType engine, final List<String> classes) {
    final String cast = engine == ConnectionType.MYSQL ? ":json" : "CAST(:json AS jsonb)";
    final PreparedBatch tests =
        handle.prepareBatch(
            "INSERT INTO test_case (json, fqnHash) VALUES (" + cast + ", :fqnHash)");
    final PreparedBatch tasks =
        handle.prepareBatch(
            "INSERT INTO task_entity (id, json, fqnHash) VALUES (:id, " + cast + ", :fqnHash)");
    final Planted planted = new Planted(new HashMap<>(), new HashMap<>(), new HashSet<>());
    for (int index = 0; index < ROWS; index++) {
      final String clazz = classes.get(index % CLASSES);
      final boolean generates = index < CLASSES * GENERATED_PER_CLASS;
      final String testId = UUID.randomUUID().toString();
      tests
          .bind("json", testCaseJson(testId, index, generates ? clazz : null))
          .bind("fqnHash", PREFIX + "t" + index)
          .add();
      final String taskId = UUID.randomUUID().toString();
      tasks
          .bind("id", taskId)
          .bind("json", taskJson(taskId, index, clazz))
          .bind("fqnHash", PREFIX + "k" + index)
          .add();
      planted.note(index, clazz, testId, taskId);
    }
    tests.execute();
    tasks.execute();
    return planted;
  }

  /** The ids this test wrote, by the class they name. */
  private record Planted(
      Map<String, Set<String>> tests, Map<String, Set<String>> tasks, Set<String> imitators) {
    void note(final int index, final String clazz, final String testId, final String taskId) {
      final int span = CLASSES * GENERATED_PER_CLASS;
      if (index < span) {
        tests.computeIfAbsent(clazz, key -> new HashSet<>()).add(testId);
        tasks.computeIfAbsent(clazz, key -> new HashSet<>()).add(taskId);
      } else if (index < 2 * span) {
        imitators.add(taskId);
      }
    }
  }

  private static String testCaseJson(final String id, final int index, final String clazz) {
    final Map<String, Object> test = new LinkedHashMap<>();
    test.put("id", id);
    test.put("name", PREFIX + "t" + index);
    test.put("entityLink", "<#E::table::gli.db.schema.t" + index + ">");
    test.put("entityFQN", "gli.db.schema.t" + index);
    test.put("updatedAt", 1L);
    test.put("updatedBy", "admin");
    test.put("deleted", false);
    if (clazz != null) {
      test.put("generatedBy", Map.of("identity", "i" + index, "class", Map.of("id", clazz)));
    }
    return JsonUtils.pojoToJson(test);
  }

  /**
   * Tasks 0 to 199 propose a test case, 200 to 399 propose a description whose value reads like a
   * test case proposal of the same class, the rest propose a description.
   */
  private static String taskJson(final String id, final int index, final String clazz) {
    final int span = CLASSES * GENERATED_PER_CLASS;
    final boolean proposes = index < span;
    final boolean imitates = index >= span && index < 2 * span;
    final String value =
        proposes || imitates
            ? JsonUtils.pojoToJson(
                Map.of(
                    "generatedBy",
                    Map.of("identity", "i" + index, "class", Map.of("id", clazz)),
                    "testCase",
                    Map.of("name", "n" + index)))
            : "a description " + index;
    final Map<String, Object> task = new LinkedHashMap<>();
    task.put("id", id);
    task.put("taskId", "GLI-" + index);
    task.put("name", PREFIX + "k" + index);
    task.put("category", "MetadataUpdate");
    task.put("type", "Suggestion");
    task.put("status", "Open");
    task.put("createdAt", 1L);
    task.put("updatedAt", 1L);
    task.put(
        "payload",
        Map.of(
            "suggestionType",
            proposes ? "TestCase" : "Description",
            "fieldPath",
            proposes ? "testCases" : "description",
            "suggestedValue",
            value));
    return JsonUtils.pojoToJson(task);
  }
}
