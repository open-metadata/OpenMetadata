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
package org.openmetadata.service.logstorage.stream;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.services.ingestionPipelines.LogStreamEvent;
import org.openmetadata.schema.entity.services.ingestionPipelines.LogStreamEventType;
import org.openmetadata.service.logstorage.stream.IngestionLogStreamManager.LogStreamRequest;
import org.openmetadata.service.logstorage.stream.IngestionLogTailer.LogStreamRun;
import org.openmetadata.service.logstorage.stream.IngestionLogTailer.RunState;
import org.openmetadata.service.logstorage.stream.IngestionLogTailer.WindowStart;
import org.openmetadata.service.logstorage.stream.LogTailSource.LogChunk;

/**
 * Whether viewers of the same run really do share one reader, and what happens once the server's
 * limits are reached. These run against the real scheduler, so they assert on observable outcomes
 * with a bounded wait rather than on internal call counts alone.
 */
class IngestionLogStreamManagerTest {

  private IngestionLogStreamManager manager;
  private TestSse sse;

  @BeforeEach
  void setUp() {
    manager = new IngestionLogStreamManager(settings(1));
    sse = new TestSse();
  }

  private static LogStreamSettings settings(int activeRuns) {
    return new LogStreamSettings(
        1, 100, 10, 4096, 1_000_000L, 600, 600, 600, 600, 600, 65_536, 1_000_000, activeRuns, 2);
  }

  @AfterEach
  void tearDown() {
    manager.shutdown();
  }

  @Test
  void twoViewersOfTheSameRunShareASingleReader() {
    CountingSource source = new CountingSource("shared output");
    LogStreamRequest request = requestFor("run-a", source);
    RecordingSseEventSink first = new RecordingSseEventSink();
    RecordingSseEventSink second = new RecordingSseEventSink();

    manager.stream(request, first, sse);
    manager.stream(request, second, sse);

    await().atMost(10, SECONDS).until(() -> !first.logs().isEmpty() && !second.logs().isEmpty());
    assertEquals(1, manager.activeRuns(), "both viewers must be served by one tailer");
    assertEquals("shared output", first.logs());
    assertEquals("shared output", second.logs());
    assertEquals(
        1, source.contentReads(), "the run's content must be read from the backend exactly once");
  }

  @Test
  void aRunPastTheServersCapacityIsRefusedRatherThanQueued() {
    manager.stream(requestFor("run-a", new CountingSource("a")), new RecordingSseEventSink(), sse);
    RecordingSseEventSink refused = new RecordingSseEventSink();

    manager.stream(requestFor("run-b", new CountingSource("b")), refused, sse);

    assertEquals(1, manager.activeRuns());
    assertEquals(LogStreamEventType.ERROR, refused.events().get(0).getEventType());
    assertTrue(refused.isClosed(), "a refused viewer must not be left hanging on an open stream");
  }

  @Test
  void aViewerPastTheConnectionCapIsRefusedRatherThanQueued() {
    LogStreamRequest request = requestFor("run-a", new CountingSource("a"));
    manager.stream(request, new RecordingSseEventSink(), sse);
    manager.stream(request, new RecordingSseEventSink(), sse);
    RecordingSseEventSink refused = new RecordingSseEventSink();

    manager.stream(request, refused, sse);

    LogStreamEvent event = refused.events().get(refused.events().size() - 1);
    assertEquals(LogStreamEventType.ERROR, event.getEventType());
    assertTrue(refused.isClosed());
  }

  @Test
  void aWindowViewerPastTheConnectionCapReceivesOnlyAnError() {
    LogStreamRun run =
        new LogStreamRun("runner", () -> new LogChunk("", "9", 9, 9), () -> RunState.RUNNING, "9");
    LogStreamEvent snapshot =
        new LogStreamEvent()
            .withRunId(run.runId())
            .withEventType(LogStreamEventType.LOGS)
            .withLogs("snapshot\n")
            .withAfter(run.startCursor());
    LogStreamRequest request = new LogStreamRequest("runner", run, new WindowStart(9, snapshot));
    manager.stream(request, new RecordingSseEventSink(), sse);
    manager.stream(request, new RecordingSseEventSink(), sse);
    RecordingSseEventSink refused = new RecordingSseEventSink();

    manager.stream(request, refused, sse);

    assertEquals(1, refused.events().size());
    assertEquals(LogStreamEventType.ERROR, refused.events().getFirst().getEventType());
    assertTrue(refused.isClosed());
  }

  @Test
  void newestViewerReceivesLiveOutputWhileAnotherViewerResumesFarBack() {
    manager.shutdown();
    manager = new IngestionLogStreamManager(settings(2));
    var history = new ArrayDeque<>(List.of(new LogChunk("old\n", "4", 0, 4)));
    LogStreamRun oldRun =
        new LogStreamRun("runner", history::pollFirst, () -> RunState.RUNNING, "0");
    RecordingSseEventSink oldViewer = new RecordingSseEventSink();
    manager.stream(
        new LogStreamRequest("runner", oldRun, new WindowStart(0, null)), oldViewer, sse);

    long latestOffset = 50_000_000;
    var upcoming =
        new ArrayDeque<>(List.of(new LogChunk("fresh\n", "fresh", latestOffset, latestOffset + 6)));
    LogStreamRun liveRun =
        new LogStreamRun("runner", upcoming::pollFirst, () -> RunState.RUNNING, "latest");
    LogStreamEvent snapshot =
        new LogStreamEvent()
            .withRunId(liveRun.runId())
            .withEventType(LogStreamEventType.LOGS)
            .withAfter(liveRun.startCursor())
            .withLogs("latest\n");
    RecordingSseEventSink liveViewer = new RecordingSseEventSink();
    manager.stream(
        new LogStreamRequest("runner", liveRun, new WindowStart(latestOffset, snapshot)),
        liveViewer,
        sse);

    await()
        .atMost(2, SECONDS)
        .until(
            () -> liveViewer.events().stream().anyMatch(event -> "fresh".equals(event.getAfter())));
    assertEquals("latest\n", liveViewer.events().getFirst().getLogs());
    assertEquals("fresh\n", liveViewer.events().getLast().getLogs());
    assertEquals(2, manager.activeRuns());
  }

  private LogStreamRequest requestFor(String key, LogTailSource source) {
    return new LogStreamRequest(
        key, new LogStreamRun(UUID.randomUUID().toString(), source, () -> RunState.RUNNING, null));
  }

  /** Hands out its content once, then reports nothing new — like a run that has already ended. */
  private static final class CountingSource implements LogTailSource {

    private final String content;
    private final AtomicInteger contentReads = new AtomicInteger();
    private boolean delivered;

    CountingSource(String content) {
      this.content = content;
    }

    int contentReads() {
      return contentReads.get();
    }

    @Override
    public synchronized LogChunk readNext() {
      LogChunk chunk = new LogChunk("", "done");
      if (!delivered) {
        delivered = true;
        contentReads.incrementAndGet();
        chunk = new LogChunk(content, "done");
      }
      return chunk;
    }
  }
}
