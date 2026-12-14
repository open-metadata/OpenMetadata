package org.openmetadata.it.alerts.runtime;

import java.time.Duration;
import org.junit.jupiter.api.AutoClose;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStore;
import org.openmetadata.service.events.consumer.runtime.port.ClaimStoreContract;
import org.openmetadata.service.events.consumer.runtime.store.JdbiClaimStore;

/** The claim store's promises on a copy of the runtime's tables, with a short lease. */
class JdbiClaimStoreIT extends ClaimStoreContract {
  @AutoClose private final ScratchSchema copy = RuntimeScratch.open();
  private final JdbiClaimStore claims = new JdbiClaimStore(copy.jdbi(), Duration.ofSeconds(2));

  @Override
  protected ClaimStore claims() {
    return claims;
  }

  @Override
  protected void passTheLease() {
    RuntimeScratch.awaitLeaseExpiry(copy.jdbi(), key);
  }
}
