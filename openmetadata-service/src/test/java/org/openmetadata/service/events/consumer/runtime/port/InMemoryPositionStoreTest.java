package org.openmetadata.service.events.consumer.runtime.port;

import java.time.Duration;
import org.openmetadata.service.events.consumer.runtime.fake.FakeDatabase;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryClaimStore;
import org.openmetadata.service.events.consumer.runtime.fake.InMemoryPositionStore;

class InMemoryPositionStoreTest extends PositionStoreContract {
  private final FakeDatabase database = new FakeDatabase();
  private final InMemoryClaimStore claims =
      new InMemoryClaimStore(database, Duration.ofSeconds(30));
  private final InMemoryPositionStore positions = new InMemoryPositionStore(database);

  @Override
  protected ClaimStore claims() {
    return claims;
  }

  @Override
  protected PositionStore positions() {
    return positions;
  }
}
