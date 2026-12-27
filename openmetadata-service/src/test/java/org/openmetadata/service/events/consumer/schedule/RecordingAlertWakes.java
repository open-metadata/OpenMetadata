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

package org.openmetadata.service.events.consumer.schedule;

import static org.mockito.Mockito.mock;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.quartz.Scheduler;

/**
 * Installs an AlertWake that counts the wakes it is asked for, each past the gap so none is held
 * back, and wakes nothing. Closing it removes it.
 */
public final class RecordingAlertWakes implements AutoCloseable {
  private final AtomicInteger requested = new AtomicInteger();

  private RecordingAlertWakes() {}

  public static RecordingAlertWakes install() {
    RecordingAlertWakes recording = new RecordingAlertWakes();
    AtomicLong clock = new AtomicLong();
    AlertWake.start(
        new AlertWake(
            mock(Scheduler.class),
            name -> Optional.empty(),
            (task, delayMs) -> {
              recording.requested.incrementAndGet();
              task.run();
            },
            () -> clock.addAndGet(AlertWake.WAKE_GAP_MS)));
    return recording;
  }

  public int requested() {
    return requested.get();
  }

  @Override
  public void close() {
    AlertWake.stop();
  }
}
