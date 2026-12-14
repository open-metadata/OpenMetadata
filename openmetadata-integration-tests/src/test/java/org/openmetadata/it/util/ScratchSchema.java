package org.openmetadata.it.util;

import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.util.jdbi.LazySqlObjectFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * A private copy of some of the migrated server's tables, for a store test: the store runs on its
 * own {@link Jdbi} against the copy and never reads or writes the server's tables, so the test owns
 * every row it sees and runs alongside any other test.
 *
 * <p>The copy has the server's columns, keys and indexes (MySQL {@code CREATE TABLE ... LIKE},
 * PostgreSQL {@code LIKE ... INCLUDING ALL}), so it always matches the shipped migrations. It has
 * none of their foreign keys, rows, views or functions: a test whose store relies on one of those
 * creates it in the copy. A PostgreSQL column numbered from a sequence gets a sequence of its own,
 * so the copy never draws numbers from the server's.
 *
 * <p>On MySQL the copy is a database of its own. On PostgreSQL it is a schema in the server's
 * database, reached as a role of its own whose search path is that schema only, so a forked server
 * or a connection pooler given just the url, user and password lands in the copy as well, and a
 * table the test forgot to copy fails instead of resolving to the server's. Closing drops the copy,
 * as does a copy that fails half made.
 */
public final class ScratchSchema implements AutoCloseable {
  private final Layout layout;
  private final Jdbi admin;
  private final String name;
  private final Login login;
  private final ConnectionType dialect;
  private final Jdbi jdbi;

  private ScratchSchema(
      Layout layout, Jdbi admin, String name, Login login, ConnectionType dialect) {
    this.layout = layout;
    this.admin = admin;
    this.name = name;
    this.login = login;
    this.dialect = dialect;
    this.jdbi = ScratchDatabase.connect(login.url(), login.user(), login.password(), dialect);
    LazySqlObjectFactory.install(jdbi);
  }

  /** Copies these tables of the suite's database. */
  public static ScratchSchema cloning(String... tables) {
    return cloning(TestSuiteBootstrap.getDatabaseContainer(), tables);
  }

  /** Copies these tables of the database a suite of another module runs its server on. */
  public static ScratchSchema cloning(JdbcDatabaseContainer<?> server, String... tables) {
    ConnectionType dialect = ConnectionType.from(server.getDriverClassName());
    Layout layout = dialect == ConnectionType.MYSQL ? new MySqlLayout() : new PostgresLayout();
    String name = "scratch_" + hex();
    Jdbi admin = ScratchDatabase.connect(server, dialect, server.getDatabaseName());
    try {
      Login login =
          admin.withHandle(handle -> layout.create(handle, server, name, List.of(tables)));
      return new ScratchSchema(layout, admin, name, login, dialect);
    } catch (RuntimeException failed) {
      admin.useHandle(handle -> layout.drop(handle, name));
      throw failed;
    }
  }

  /** A Jdbi on the copy, configured as the server configures its own. */
  public Jdbi jdbi() {
    return jdbi;
  }

  /** The copy's database on MySQL, its schema on PostgreSQL. */
  public String name() {
    return name;
  }

  /** The JDBC url that reaches the copy, for a forked server. */
  public String url() {
    return login.url();
  }

  public String user() {
    return login.user();
  }

  public String password() {
    return login.password();
  }

  /** The database the url names, for a connection pooler in front of it. */
  public String database() {
    return login.database();
  }

  public ConnectionType dialect() {
    return dialect;
  }

  @Override
  public void close() {
    admin.useHandle(handle -> layout.drop(handle, name));
  }

  private static String hex() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  private record Login(String url, String database, String user, String password) {}

  private interface Layout {
    Login create(Handle admin, JdbcDatabaseContainer<?> server, String name, List<String> tables);

    void drop(Handle admin, String name);
  }

  private static final class MySqlLayout implements Layout {
    @Override
    public Login create(
        Handle admin, JdbcDatabaseContainer<?> server, String name, List<String> tables) {
      admin.execute("CREATE DATABASE `" + name + "`");
      tables.forEach(
          table ->
              admin.execute(
                  "CREATE TABLE `%s`.`%s` LIKE `%s`.`%s`"
                      .formatted(name, table, server.getDatabaseName(), table)));
      return new Login(
          ScratchDatabase.urlOf(server, ConnectionType.MYSQL, name),
          name,
          ScratchDatabase.userOf(server, ConnectionType.MYSQL),
          server.getPassword());
    }

    @Override
    public void drop(Handle admin, String name) {
      admin.execute("DROP DATABASE IF EXISTS `" + name + "`");
    }
  }

  private static final class PostgresLayout implements Layout {
    private record NumberedColumn(String table, String column) {}

    // A superuser, so it reaches the tables the server's user creates in its schema; its search
    // path keeps every unqualified name in the copy.
    @Override
    public Login create(
        Handle admin, JdbcDatabaseContainer<?> server, String name, List<String> tables) {
      String password = hex();
      admin.execute("CREATE ROLE " + name + " LOGIN SUPERUSER PASSWORD '" + password + "'");
      admin.execute("CREATE SCHEMA " + name);
      admin.execute("ALTER ROLE " + name + " SET search_path TO " + name);
      tables.forEach(
          table ->
              admin.execute(
                  "CREATE TABLE %s.%s (LIKE public.%s INCLUDING ALL)"
                      .formatted(name, table, table)));
      numberedColumns(admin, name).forEach(column -> ownSequence(admin, name, column));
      return new Login(
          ScratchDatabase.urlOf(server, ConnectionType.POSTGRES, server.getDatabaseName()),
          server.getDatabaseName(),
          name,
          password);
    }

    @Override
    public void drop(Handle admin, String name) {
      admin
          .createQuery(
              "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE usename = :role")
          .bind("role", name)
          .mapTo(Boolean.class)
          .list();
      admin.execute("DROP SCHEMA IF EXISTS " + name + " CASCADE");
      admin.execute("DROP ROLE IF EXISTS " + name);
    }

    // LIKE copies a serial column's default, which draws from the server's sequence.
    private static List<NumberedColumn> numberedColumns(Handle admin, String schema) {
      return admin
          .createQuery(
              "SELECT table_name, column_name FROM information_schema.columns"
                  + " WHERE table_schema = :schema AND column_default LIKE 'nextval(%'")
          .bind("schema", schema)
          .map((rs, ctx) -> new NumberedColumn(rs.getString(1), rs.getString(2)))
          .list();
    }

    private static void ownSequence(Handle admin, String schema, NumberedColumn numbered) {
      String sequence = "%s.\"%s_%s_seq\"".formatted(schema, numbered.table(), numbered.column());
      String column = "%s.\"%s\".\"%s\"".formatted(schema, numbered.table(), numbered.column());
      admin.execute("CREATE SEQUENCE " + sequence + " OWNED BY " + column);
      admin.execute(
          "ALTER TABLE %s.\"%s\" ALTER COLUMN \"%s\" SET DEFAULT nextval('%s')"
              .formatted(schema, numbered.table(), numbered.column(), sequence));
    }
  }
}
