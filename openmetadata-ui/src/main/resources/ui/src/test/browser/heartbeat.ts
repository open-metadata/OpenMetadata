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

/**
 * Records the longest gap between ticks of a timer on the main thread: a
 * frozen tab shows up as one long gap. `restart` forgets the gaps so far, so
 * the app's own first mount does not count against the work being measured.
 */
export const startHeartbeat = (intervalMs: number) => {
  const heartbeat = { ticks: 0, longestGapMs: 0 };
  let last = performance.now();
  const timer = setInterval(() => {
    const now = performance.now();
    heartbeat.longestGapMs = Math.max(heartbeat.longestGapMs, now - last);
    heartbeat.ticks += 1;
    last = now;
  }, intervalMs);

  return {
    heartbeat,
    restart: () => {
      heartbeat.longestGapMs = 0;
      last = performance.now();
    },
    stop: () => clearInterval(timer),
  };
};
