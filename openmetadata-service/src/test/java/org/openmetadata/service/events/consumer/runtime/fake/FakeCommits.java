package org.openmetadata.service.events.consumer.runtime.fake;

import java.util.Map;
import org.openmetadata.service.events.consumer.api.FencedWork;

/**
 * Fenced commits on the fake database for a test that drives a consumer's turn itself, with no
 * lease to check: the work's staged writes apply when it returns and are dropped when it throws.
 */
public final class FakeCommits {
  private FakeCommits() {}

  public static <T> T commit(FencedWork<T> work) throws Exception {
    InMemoryTurnTransaction tx = new InMemoryTurnTransaction(Map.of());
    T result = work.run(tx);
    tx.apply();
    return result;
  }
}
