package org.openmetadata.it.alerts.runtime;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * The two-server tests with both servers behind PgBouncer in transaction mode, where consecutive
 * statements of one connection may run on different database sessions. Four server connections
 * serve every client, so sessions are shared for real. PostgreSQL only. Each test gets a PgBouncer
 * of its own, logged in as its copy's role, whose search path puts every session in the copy.
 */
@Tag("multi-node")
class TwoServerConsumerPgBouncerIT extends TwoServerConsumerTests {
  private static final DockerImageName IMAGE =
      DockerImageName.parse("edoburu/pgbouncer:v1.24.1-p1");
  private static final int PORT = 5432;

  // Closed after the servers stop and before the copy is dropped.
  @AutoClose private GenericContainer<?> bouncer;

  @BeforeAll
  static void onPostgresOnly() {
    assumeTrue(
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES,
        "PgBouncer fronts PostgreSQL only");
  }

  @Override
  RuntimeNode.Connection connect(ScratchSchema copy) {
    int databasePort = TestSuiteBootstrap.getDatabaseContainer().getMappedPort(PORT);
    Testcontainers.exposeHostPorts(databasePort);
    bouncer =
        new GenericContainer<>(IMAGE)
            .withEnv("DB_HOST", "host.testcontainers.internal")
            .withEnv("DB_PORT", String.valueOf(databasePort))
            .withEnv("DB_USER", copy.user())
            .withEnv("DB_PASSWORD", copy.password())
            .withEnv("AUTH_TYPE", "scram-sha-256")
            .withEnv("POOL_MODE", "transaction")
            .withEnv("DEFAULT_POOL_SIZE", "4")
            .withEnv("MAX_CLIENT_CONN", "200")
            .withExposedPorts(PORT)
            .waitingFor(Wait.forListeningPort());
    bouncer.start();
    // Transaction pooling cannot keep a session's prepared statements, so none are prepared.
    String url =
        "jdbc:postgresql://%s:%d/%s?prepareThreshold=0"
            .formatted(bouncer.getHost(), bouncer.getMappedPort(PORT), copy.database());
    return new RuntimeNode.Connection(url, copy.user(), copy.password());
  }
}
