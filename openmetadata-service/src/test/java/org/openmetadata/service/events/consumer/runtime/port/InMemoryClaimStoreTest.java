package org.openmetadata.service.events.consumer.runtime.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;

class InMemoryClaimStoreTest extends ClaimStoreContract {
  private static final Duration LEASE = Duration.ofSeconds(30);
  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryClaimStore claims = new InMemoryClaimStore(database, LEASE);

  @Override
  protected ClaimStore claims() {
    return claims;
  }

  @Override
  protected void passTheLease() {
    database.advance(LEASE.plusSeconds(1));
  }

  // A consumer's own rows go through a data access object its fenced work attaches; the real
  // transaction rolls them back with the position when the work throws, and so must the fake.
  @Test
  void rowsARegisteredFakeWroteAreGoneWhenTheWorkThrows() throws Exception {
    List<String> stored = new ArrayList<>();
    claims.register(Rows.class, tx -> row -> tx.stage(() -> stored.add(row)));
    ConsumerKey key = new ConsumerKey("rolled-back");
    claims.ensure(List.of(key));
    TurnClaim claim = claims.take(key).orElseThrow();

    assertThrows(
        IllegalStateException.class,
        () ->
            claim.commit(
                tx -> {
                  tx.attach(Rows.class).write("written before the failure");
                  throw new IllegalStateException("the work failed after writing a row");
                }));

    assertEquals(List.of(), stored, "rows of a commit whose work threw");
  }

  /** A consumer's own data access object, as its fenced work attaches it. */
  @FunctionalInterface
  interface Rows {
    void write(String row);
  }
}
