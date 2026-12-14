package org.openmetadata.it.alerts.runtime;

import java.util.List;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/**
 * The tables of the two-server tests, in the test's copy of the runtime's tables: the rows test
 * consumers write in their fenced commits, the marks they write on their own connection as they
 * go, which survive a refused commit, and the gates the test holds a consumer at.
 */
final class NodeTables {
  static final String REACHED = "reached";
  static final String COMMITTED = "committed";
  static final String REFUSED = "refused";
  static final String STOPPING = "stopping";
  private static final String GATE_LOCK =
      "SELECT consumerKey FROM consumer_node_gate WHERE consumerKey = :key FOR UPDATE";

  private NodeTables() {}

  /** A row a consumer writes with its position, so it is written once whoever writes it. */
  public interface NodeRows {
    @SqlUpdate(
        "INSERT INTO consumer_node_row (consumerKey, eventOffset, server) VALUES (:key, :offset, :server)")
    void insert(
        @Bind("key") String key, @Bind("offset") long offset, @Bind("server") String server);
  }

  /** What a consumer did, as {@code server/what}, in the order it did it. */
  record Mark(long offset, String server, String what) {}

  /** A row a consumer committed. */
  record Row(long offset, String server) {}

  /**
   * A consumer's gate, closed while the test holds the lock on its row: a consumer that reaches an
   * event marked for its server waits at the gate, its turn in progress, until the test opens it.
   */
  static final class Gate {
    private final Handle holder;

    private Gate(Handle holder) {
      this.holder = holder;
    }

    static Gate closed(Jdbi jdbi, String key) {
      jdbi.useHandle(
          handle -> handle.execute("INSERT INTO consumer_node_gate (consumerKey) VALUES (?)", key));
      Handle holder = jdbi.open();
      holder.begin();
      holder.createQuery(GATE_LOCK).bind("key", key).mapTo(String.class).one();
      return new Gate(holder);
    }

    /** Lets the waiting consumer go on; opening an open gate does nothing. */
    void open() {
      if (!holder.isClosed()) {
        holder.rollback();
        holder.close();
      }
    }
  }

  static void create(Jdbi jdbi) {
    jdbi.useHandle(
        handle -> {
          handle.execute(
              "CREATE TABLE consumer_node_row (consumerKey VARCHAR(64) NOT NULL,"
                  + " eventOffset BIGINT NOT NULL, server VARCHAR(64) NOT NULL)");
          handle.execute(
              "CREATE TABLE consumer_node_mark (consumerKey VARCHAR(64) NOT NULL,"
                  + " eventOffset BIGINT NOT NULL, server VARCHAR(64) NOT NULL,"
                  + " what VARCHAR(16) NOT NULL, markedAt BIGINT NOT NULL)");
          handle.execute(
              "CREATE TABLE consumer_node_gate (consumerKey VARCHAR(64) NOT NULL PRIMARY KEY)");
        });
  }

  /** Waits at the consumer's gate while the test holds it closed; passes at once if it has none. */
  static void passGate(Jdbi jdbi, String key) {
    jdbi.useTransaction(
        handle -> handle.createQuery(GATE_LOCK).bind("key", key).mapTo(String.class).findOne());
  }

  static void mark(Jdbi jdbi, String key, long offset, String server, String what) {
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    "INSERT INTO consumer_node_mark (consumerKey, eventOffset, server, what,"
                        + " markedAt) VALUES (:key, :offset, :server, :what, :at)")
                .bind("key", key)
                .bind("offset", offset)
                .bind("server", server)
                .bind("what", what)
                .bind("at", System.currentTimeMillis())
                .execute());
  }

  /** Marks that a server began to stop: from now on its turns end at their next check. */
  static void markStopping(Jdbi jdbi, String server) {
    mark(jdbi, server, 0, server, STOPPING);
  }

  static boolean stopping(Jdbi jdbi, String server) {
    return marks(jdbi, server).contains(new Mark(0, server, STOPPING));
  }

  static List<Row> rows(Jdbi jdbi, String key) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT eventOffset, server FROM consumer_node_row WHERE consumerKey = :key"
                        + " ORDER BY eventOffset, server")
                .bind("key", key)
                .map((rs, ctx) -> new Row(rs.getLong(1), rs.getString(2)))
                .list());
  }

  static List<Mark> marks(Jdbi jdbi, String key) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT eventOffset, server, what FROM consumer_node_mark WHERE consumerKey ="
                        + " :key ORDER BY markedAt, eventOffset")
                .bind("key", key)
                .map((rs, ctx) -> new Mark(rs.getLong(1), rs.getString(2), rs.getString(3)))
                .list());
  }

  static long firstMarkAt(Jdbi jdbi, String key, String server, String what) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT COALESCE(MIN(markedAt), 0) FROM consumer_node_mark WHERE consumerKey ="
                        + " :key AND server = :server AND what = :what")
                .bind("key", key)
                .bind("server", server)
                .bind("what", what)
                .mapTo(Long.class)
                .one());
  }
}
