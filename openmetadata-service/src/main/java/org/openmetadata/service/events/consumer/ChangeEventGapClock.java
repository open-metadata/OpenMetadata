/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.events.consumer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventRecord;

/**
 * When each gap in the change_event offsets was first seen. A consumer stops at a gap and skips it
 * once it has stayed unfilled for a timeout; timing that from when the consumer reaches the gap made
 * every gap behind the first cost a full timeout of its own, although a consumer reading a batch
 * sees the later gaps long before it reaches them. Timing each gap from its first sighting lets the
 * waits overlap.
 *
 * <p>A gap is a property of the change_event log, so one clock serves every consumer in the
 * process. It is in memory and bounded: after a restart, or once an entry is evicted, a gap is timed
 * from when it is reached again, as before.
 */
public final class ChangeEventGapClock {
  private static final int MAX_TRACKED_GAPS = 4096;

  private static final Map<Long, Long> FIRST_SEEN_BY_GAP_START =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Long> eldest) {
          return size() > MAX_TRACKED_GAPS;
        }
      };

  private ChangeEventGapClock() {}

  /** Records the first sighting of every gap after {@code currentOffset} in a read batch. */
  public static synchronized void observe(
      long currentOffset, List<ChangeEventRecord> records, long now) {
    long expected = currentOffset + 1;
    for (ChangeEventRecord eventRecord : records) {
      if (eventRecord.offset() > expected) {
        FIRST_SEEN_BY_GAP_START.putIfAbsent(expected, now);
      }
      expected = Math.max(expected, eventRecord.offset() + 1);
    }
  }

  /**
   * The gap wait to plan with: the consumer's stored wait when it has one, else when the gap right
   * after {@code currentOffset} was first seen, else {@code 0} for a gap not seen before.
   */
  public static synchronized long waitSince(long currentOffset, long storedWaitSince) {
    return storedWaitSince != 0L
        ? storedWaitSince
        : FIRST_SEEN_BY_GAP_START.getOrDefault(currentOffset + 1, 0L);
  }

  static synchronized void clear() {
    FIRST_SEEN_BY_GAP_START.clear();
  }
}
