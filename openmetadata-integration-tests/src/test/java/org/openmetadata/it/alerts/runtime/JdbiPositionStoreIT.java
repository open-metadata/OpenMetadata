package org.openmetadata.it.alerts.runtime;

import java.time.Duration;
import org.junit.jupiter.api.AutoClose;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.PositionStore;
import org.openmetadata.service.events.consumer.runtime.port.PositionStoreContract;
import org.openmetadata.service.events.consumer.runtime.store.JdbiClaimStore;
import org.openmetadata.service.events.consumer.runtime.store.JdbiPositionStore;

/** The position store's promises on a copy of the runtime's tables. */
class JdbiPositionStoreIT extends PositionStoreContract {
  @AutoClose private final ScratchSchema copy = RuntimeScratch.open();
  private final JdbiClaimStore claims = new JdbiClaimStore(copy.jdbi(), Duration.ofSeconds(30));
  private final JdbiPositionStore positions = new JdbiPositionStore(copy.jdbi());

  @Override
  protected ClaimStore claims() {
    return claims;
  }

  @Override
  protected PositionStore positions() {
    return positions;
  }
}
