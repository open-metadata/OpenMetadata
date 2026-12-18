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

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

/**
 * Whether a run has stopped moving on every server: no batch here, and no change in the processed
 * count of its partitions anywhere, for longer than the stall window. The coordinator renews the
 * job's lock and heartbeat until the run ends, so without this a run whose workers had all gone, or
 * were wedged, looked alive to every orphan sweep and waited for ever. Once the run has stalled the
 * coordinator stops vouching for it and the sweep can fail it; it vouches again as soon as the run
 * moves. Used by the lock-refresh thread only. See
 * ADR:2026-11-18-the-reindex-orphan-sweep-fails-a-job-only-under-its-lock-and-unchanged.
 */
final class RunProgressWatch {
  private final long stallMs;
  private long processed = Long.MIN_VALUE;
  private long processedChangedAt;

  RunProgressWatch(long stallMs) {
    this.stallMs = stallMs;
  }

  /**
   * Notes the processed count read at {@code now}; returns whether neither it nor this server's
   * own progress, at {@code localProgressAt}, has moved for longer than the stall window.
   */
  boolean stalled(long processedNow, long localProgressAt, long now) {
    if (processedNow != processed) {
      processed = processedNow;
      processedChangedAt = now;
    }
    return now - Math.max(processedChangedAt, localProgressAt) > stallMs;
  }
}
