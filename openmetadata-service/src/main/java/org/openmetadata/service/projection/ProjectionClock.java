/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.projection;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * The database's time, read through the local clock plus an offset the worker refreshes. Leases
 * and retry times are compared across servers, so they must not depend on each server's own clock;
 * reading the database's time for every claim would cost a round trip each.
 */
public final class ProjectionClock extends Clock {
  private volatile long offsetMillis;

  /** Re-reads the database's time; a server whose clock drifts follows it within one refresh. */
  public void synchronize(final Jdbi jdbi, final ConnectionType dialect) {
    final String query =
        switch (dialect) {
          case MYSQL -> "SELECT CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)";
          case POSTGRES -> "SELECT CAST(EXTRACT(EPOCH FROM clock_timestamp()) * 1000 AS BIGINT)";
        };
    final long before = System.currentTimeMillis();
    final long database =
        jdbi.withHandle(handle -> handle.createQuery(query).mapTo(Long.class).one());
    final long after = System.currentTimeMillis();
    offsetMillis = database - (before + (after - before) / 2);
  }

  @Override
  public long millis() {
    return System.currentTimeMillis() + offsetMillis;
  }

  @Override
  public Instant instant() {
    return Instant.ofEpochMilli(millis());
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(final ZoneId zone) {
    throw new UnsupportedOperationException("The projection clock is always UTC");
  }
}
