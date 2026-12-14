package org.openmetadata.service.events.consumer.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A server runs one worker for every 8 connections of its database pool, so the workers' two
 * connections each stay within a quarter of the pool, with at least 2 workers and at most 10.
 */
class ConsumerRuntimeAssemblyTest {

  @ParameterizedTest(name = "a pool of {0} runs {1} workers")
  @CsvSource({"100, 10", "50, 6", "30, 3", "16, 2", "8, 2"})
  void workersFollowTheDatabasePool(int poolSize, int workers) {
    assertEquals(workers, ConsumerRuntimeAssembly.workersFor(poolSize), "workers");
  }
}
