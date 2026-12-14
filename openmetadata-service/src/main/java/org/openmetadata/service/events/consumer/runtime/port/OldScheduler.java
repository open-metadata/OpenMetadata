package org.openmetadata.service.events.consumer.runtime.port;

import java.time.Duration;
import java.util.List;

/**
 * The alert scheduler of the previous release, seen only through the rows it keeps. During a
 * rolling update a server of that release may still run alerts on it; this release must not run
 * them beside it, and removes what it leaves behind once it is gone.
 */
public interface OldScheduler {
  /** For a runtime with no previous release to hand over from. */
  OldScheduler NONE =
      new OldScheduler() {
        @Override
        public List<CheckIn> checkInsWithin(Duration age) {
          return List.of();
        }

        @Override
        public int deleteLeftovers() {
          return 0;
        }
      };

  /** The servers whose old alert scheduler checked in within this age, on the database's clock. */
  List<CheckIn> checkInsWithin(Duration age);

  /** Deletes every row of the old alert scheduler, and no row of any other scheduler. */
  int deleteLeftovers();

  /** One server's last check-in, at the time that server wrote. */
  record CheckIn(String server, long checkedInAt) {}
}
