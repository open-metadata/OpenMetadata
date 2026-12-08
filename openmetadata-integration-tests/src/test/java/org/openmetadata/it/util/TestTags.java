package org.openmetadata.it.util;

/**
 * The JUnit tags that decide where an integration test class runs. A tag goes on the class, never
 * on a method, and always through these constants. The IT pom filters on the values: the
 * concurrent lanes leave out {@link #SERIAL}, {@link #MULTI_NODE}, {@link #SCALE}, {@link
 * #BENCHMARK} and {@link #LOAD}; the {@code global-state} lane runs only {@link #SERIAL}. The
 * merge queue runs every lane. Scale, benchmark and load tests are measurements that move to their
 * own module and run on demand; until then these tags keep them out of every merge-queue lane
 * (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane).
 */
public final class TestTags {
  /**
   * Needs the whole server to itself: it changes, or asserts on, state other tests share and cannot
   * scope to its own data. Runs alone in the {@code global-state} lane. The class Javadoc names
   * that state and why it cannot be scoped.
   */
  public static final String SERIAL = "serial";

  /** Starts extra servers in its own JVM; runs in the {@code multi-node} lane. */
  public static final String MULTI_NODE = "multi-node";

  /** Needs the RDF store; runs in the {@code rdf} lane. */
  public static final String RDF = "rdf";

  /** Measures behaviour at scale; runs on demand, never in a merge-queue lane. */
  public static final String SCALE = "scale";

  /** Measures cost or latency; runs on demand, never in a merge-queue lane. */
  public static final String BENCHMARK = "benchmark";

  /** Drives load against the server; runs on demand, never in a merge-queue lane. */
  public static final String LOAD = "load";

  private TestTags() {}
}
