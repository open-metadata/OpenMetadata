package org.openmetadata.it.util;

import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.SqlStatements;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.SqlObjects;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareAnnotationSqlLocator;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * An empty database on the suite's database server, for SQL and migration tests that need a schema
 * they build themselves instead of the running server's. It uses the lane's dialect, so the MySQL
 * and PostgreSQL lanes each cover theirs, and is dropped when the test body returns.
 */
public final class ScratchDatabase {
  private ScratchDatabase() {}

  public static ConnectionType dialect() {
    return TestSuiteBootstrap.getConnectionType();
  }

  public static void withDatabase(Consumer<Handle> body) {
    withJdbi(jdbi -> jdbi.useHandle(body::accept));
  }

  public static void withJdbi(Consumer<Jdbi> body) {
    try (Named scratch = open()) {
      body.accept(scratch.jdbi());
    }
  }

  /**
   * An empty database kept until it is closed, for a test that hands it to other processes: a
   * forked server reaches it at {@code url}, a container at the server's mapped {@code port}.
   */
  public record Named(String name, String url, String user, String password, int port, Jdbi jdbi)
      implements AutoCloseable {
    @Override
    public void close() {
      JdbcDatabaseContainer<?> server = TestSuiteBootstrap.getDatabaseContainer();
      connect(server, dialect(), server.getDatabaseName())
          .useHandle(
              handle ->
                  handle.execute(
                      "DROP DATABASE "
                          + name
                          + (dialect() == ConnectionType.POSTGRES ? " WITH (FORCE)" : "")));
    }
  }

  public static Named open() {
    JdbcDatabaseContainer<?> server = TestSuiteBootstrap.getDatabaseContainer();
    ConnectionType dialect = dialect();
    boolean mysql = dialect == ConnectionType.MYSQL;
    String name = "scratch_" + UUID.randomUUID().toString().replace("-", "");
    connect(server, dialect, server.getDatabaseName())
        .useHandle(handle -> handle.execute("CREATE DATABASE " + name));
    return new Named(
        name,
        urlOf(server, dialect, name),
        userOf(server, dialect),
        server.getPassword(),
        server.getMappedPort(mysql ? 3306 : 5432),
        connect(server, dialect, name));
  }

  static Jdbi connect(JdbcDatabaseContainer<?> server, ConnectionType dialect, String database) {
    return connect(
        urlOf(server, dialect, database), userOf(server, dialect), server.getPassword(), dialect);
  }

  static Jdbi connect(String url, String user, String password, ConnectionType dialect) {
    Jdbi jdbi = Jdbi.create(url, user, password);
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.getConfig(SqlStatements.class).setUnusedBindingAllowed(true);
    jdbi.getConfig(SqlObjects.class)
        .setSqlLocator(new ConnectionAwareAnnotationSqlLocator(dialect.label));
    return jdbi;
  }

  static String urlOf(JdbcDatabaseContainer<?> server, ConnectionType dialect, String database) {
    boolean mysql = dialect == ConnectionType.MYSQL;
    return "jdbc:%s://%s:%d/%s%s"
        .formatted(
            mysql ? "mysql" : "postgresql",
            server.getHost(),
            server.getMappedPort(mysql ? 3306 : 5432),
            database,
            mysql ? "?allowPublicKeyRetrieval=true&useSSL=false" : "");
  }

  // MySQLContainer gives root the same password as its user; only root may create databases.
  static String userOf(JdbcDatabaseContainer<?> server, ConnectionType dialect) {
    return dialect == ConnectionType.MYSQL ? "root" : server.getUsername();
  }
}
