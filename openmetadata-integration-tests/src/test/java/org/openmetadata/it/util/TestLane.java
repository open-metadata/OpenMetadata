package org.openmetadata.it.util;

/**
 * The lane an integration test class runs in, as the value of its JUnit tag: {@code
 * @Tag(TestLane.SERIAL)}. The tag goes on the class, never on a method, and always through these
 * constants. A class with no lane tag runs in the concurrent lanes. The IT pom filters on the
 * values: the concurrent lanes leave out {@link #SERIAL}, {@link #MULTI_NODE}, {@link #RDF},
 * {@link #SEARCH_CLUSTER}, {@link #SCALE}, {@link #BENCHMARK} and {@link #LOAD}; the serial lane
 * runs only {@link #SERIAL}; the {@code rdf} lane runs only {@link #RDF}; the nightly {@code
 * search-it} suite runs only {@link #SEARCH_CLUSTER}.
 * Scale, benchmark and load tests are measurements that move to their own module; until then these
 * tags keep them out of every merge-queue lane. The nightly {@code scale-it} suite runs every
 * {@link #SCALE} test; the others run on demand
 * (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane).
 */
public final class TestLane {
  /**
   * Needs the whole server to itself: it changes, or asserts on, state other tests share and cannot
   * scope to its own data. Runs one class at a time: in CI in the {@code serial-N} shards, locally
   * in the {@code global-state} Maven lane; a class also tagged {@link #RDF} runs one at a time in
   * its {@code rdf} shard, before that shard's other classes. The class Javadoc names that state and
   * why it cannot be scoped.
   */
  public static final String SERIAL = "serial";

  /** Starts extra servers in its own JVM; runs in the {@code multi-node} lane. */
  public static final String MULTI_NODE = "multi-node";

  /** Needs the RDF store; runs in the {@code rdf} lane, its {@link #SERIAL} classes first. */
  public static final String RDF = "rdf";

  /**
   * Needs the whole search cluster to itself: it resets, reindexes or pauses search state every
   * class shares. Runs one class at a time in the nightly {@code search-it} suite, never in a
   * merge-queue lane (the named, temporary exception in the decision record).
   */
  public static final String SEARCH_CLUSTER = "search-cluster";

  /** Measures behaviour at scale; runs in the nightly {@code scale-it} suite. */
  public static final String SCALE = "scale";

  /** Measures cost or latency; runs on demand, never in a merge-queue lane. */
  public static final String BENCHMARK = "benchmark";

  /** Drives load against the server; runs on demand, never in a merge-queue lane. */
  public static final String LOAD = "load";

  private TestLane() {}
}
