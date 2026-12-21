package org.openmetadata.it.util;

import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;
import org.jdbi.v3.core.Handle;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Tables of the suite's migrated schema, recreated in a {@link ScratchDatabase}: a migration test
 * runs its step on the server's own definition of the tables the step touches (columns, generated
 * columns, keys and indexes), and copies in only the rows it owns. The shared database is only read.
 */
public final class ScratchTables {
  private ScratchTables() {}

  /** Creates each table in {@code scratch} as the suite's migrated schema defines it. */
  public static void create(Handle scratch, String... tables) {
    for (String table : tables) {
      if (ScratchDatabase.dialect() == ConnectionType.MYSQL) {
        scratch.execute("CREATE TABLE " + table + " LIKE " + sharedDatabase() + "." + table);
      } else {
        createOnPostgres(scratch, table);
      }
    }
  }

  /** Copies the rows of {@code table} whose {@code column} is one of {@code values}. */
  public static void copyRows(
      Handle scratch, String table, String column, Collection<String> values) {
    if (ScratchDatabase.dialect() == ConnectionType.MYSQL) {
      String columns = storedColumns(table, "`");
      scratch
          .createUpdate(
              "INSERT INTO %s (%s) SELECT %s FROM %s.%s WHERE `%s` IN (<values>)"
                  .formatted(table, columns, columns, sharedDatabase(), table, column))
          .bindList("values", List.copyOf(values))
          .execute();
    } else {
      copyOnPostgres(scratch, table, column, values);
    }
  }

  private static String sharedDatabase() {
    return TestSuiteBootstrap.getDatabaseContainer().getDatabaseName();
  }

  // A generated column cannot be written; it is computed again from the copied columns.
  private static String storedColumns(String table, String quote) {
    String sql =
        ScratchDatabase.dialect() == ConnectionType.MYSQL
            ? "SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                + " AND table_name = :table AND generation_expression = ''"
                + " ORDER BY ordinal_position"
            : "SELECT attname FROM pg_attribute WHERE attrelid = to_regclass(:table)"
                + " AND attnum > 0 AND NOT attisdropped AND attgenerated = '' ORDER BY attnum";
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle -> handle.createQuery(sql).bind("table", table).mapTo(String.class).list())
        .stream()
        .map(name -> quote + name + quote)
        .collect(Collectors.joining(", "));
  }

  private static void copyOnPostgres(
      Handle scratch, String table, String column, Collection<String> values) {
    List<String> rows =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery(
                            "SELECT row_to_json(t)::text FROM %s t WHERE %s IN (<values>)"
                                .formatted(table, column))
                        .bindList("values", List.copyOf(values))
                        .mapTo(String.class)
                        .list());
    String columns = storedColumns(table, "\"");
    for (String row : rows) {
      scratch
          .createUpdate(
              "INSERT INTO %s (%s) SELECT %s FROM json_populate_record(NULL::%s, CAST(:row AS json))"
                  .formatted(table, columns, columns, table))
          .bind("row", row)
          .execute();
    }
  }

  // PostgreSQL cannot read another database, so the definition is rebuilt from the catalog.
  private static void createOnPostgres(Handle scratch, String table) {
    List<String> parts =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle -> {
                  List<String> definition =
                      handle
                          .createQuery(POSTGRES_COLUMNS)
                          .bind("table", table)
                          .mapTo(String.class)
                          .list();
                  definition.addAll(
                      handle
                          .createQuery(POSTGRES_CONSTRAINTS)
                          .bind("table", table)
                          .mapTo(String.class)
                          .list());
                  return definition;
                });
    scratch.execute("CREATE TABLE " + table + " (" + String.join(", ", parts) + ")");
    TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(POSTGRES_INDEXES)
                    .bind("table", table)
                    .mapTo(String.class)
                    .list())
        .forEach(scratch::execute);
  }

  // A serial column is declared serial again, so the scratch database owns its sequence.
  private static final String POSTGRES_COLUMNS =
      """
      SELECT quote_ident(a.attname) || ' '
        || CASE WHEN pg_get_expr(d.adbin, d.adrelid) LIKE 'nextval(%'
                THEN CASE a.atttypid WHEN 'int8'::regtype THEN 'BIGSERIAL'
                                     WHEN 'int2'::regtype THEN 'SMALLSERIAL' ELSE 'SERIAL' END
                ELSE format_type(a.atttypid, a.atttypmod) END
        || CASE a.attidentity WHEN 'a' THEN ' GENERATED ALWAYS AS IDENTITY'
                              WHEN 'd' THEN ' GENERATED BY DEFAULT AS IDENTITY' ELSE '' END
        || CASE WHEN a.attgenerated = 's'
                THEN ' GENERATED ALWAYS AS (' || pg_get_expr(d.adbin, d.adrelid) || ') STORED'
                WHEN d.adbin IS NOT NULL AND pg_get_expr(d.adbin, d.adrelid) NOT LIKE 'nextval(%'
                THEN ' DEFAULT ' || pg_get_expr(d.adbin, d.adrelid) ELSE '' END
        || CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE '' END
      FROM pg_attribute a
      LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
      WHERE a.attrelid = to_regclass(:table) AND a.attnum > 0 AND NOT a.attisdropped
      ORDER BY a.attnum
      """;

  private static final String POSTGRES_CONSTRAINTS =
      """
      SELECT 'CONSTRAINT ' || quote_ident(conname) || ' ' || pg_get_constraintdef(oid)
      FROM pg_constraint
      WHERE conrelid = to_regclass(:table) AND contype IN ('p', 'u', 'c')
      ORDER BY conname
      """;

  private static final String POSTGRES_INDEXES =
      """
      SELECT indexdef FROM pg_indexes
      WHERE schemaname = current_schema() AND tablename = lower(:table)
        AND indexname NOT IN (SELECT conname FROM pg_constraint WHERE conrelid = to_regclass(:table))
      ORDER BY indexname
      """;
}
