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

package org.openmetadata.service.events.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.events.AlertGapWait;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.ledger.AlertLedger;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.events.consumer.schedule.RecordingAlertWakes;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventRecord;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventSize;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;
import org.openmetadata.service.util.DIContainer;

/**
 * Where a run of ticks leaves an alert's position. The change_event table and the alert's rows live
 * in memory; the reads, the cursor and the commit are the production ones. Reading nothing once the
 * position is at the newest offset must leave no committed event for a later tick than before.
 */
class CursorParityTest {
  private static final long SMALL = 100L;
  private static final String WORKFLOW_ALERT = "WorkflowEventConsumer";
  private static final long OVER_HALF_THE_BUDGET = ChangeEventDAO.MAX_BYTES_PER_READ / 2 + 1;

  private final NavigableMap<Long, Long> changeEventBytes = new TreeMap<>();
  private final Map<String, String> alertRows = new HashMap<>();
  private final List<Integer> eventReadsPerTick = new ArrayList<>();
  private final List<Integer> followUpsPerTick = new ArrayList<>();
  private IntSupplier followUpsRequested = () -> 0;
  private final EventSubscription alert =
      new EventSubscription().withId(UUID.randomUUID()).withName("parity").withBatchSize(100);

  @Test
  void aBacklogLongerThanABatchDrainsOneBatchPerTick() {
    events(1, 101, SMALL);
    position(0L);

    assertEquals(List.of(100L, 101L, 101L), positionsAfterTicks(3));
    assertEquals(List.of(1, 1, 0), eventReadsPerTick, "only the tick at the newest reads none");
  }

  @Test
  void aReadCutShortByItsByteBudgetIsResumedByTheNextTick() {
    events(1, 3, OVER_HALF_THE_BUDGET);
    position(0L);

    assertEquals(List.of(1L, 2L, 3L, 3L), positionsAfterTicks(4));
    assertEquals(List.of(1, 1, 1, 0), eventReadsPerTick, "only the tick at the newest reads none");
  }

  @Test
  void aGapHoldsThePositionAndEveryTickLooksAgain() {
    events(8, 8, SMALL);
    events(10, 10, SMALL);
    position(7L);

    assertEquals(List.of(8L, 8L, 8L), positionsAfterTicks(3));
    assertEquals(List.of(1, 1, 1), eventReadsPerTick, "a position behind the newest always reads");
  }

  @Test
  void anExpiredGapIsSteppedOverAndTheNextTickReadsPastIt() {
    events(10, 10, SMALL);
    position(8L);
    gapWaitingAt(8L, System.currentTimeMillis() - AbstractEventConsumer.GAP_RESOLVE_TIMEOUT_MS);

    assertEquals(List.of(9L, 10L, 10L), positionsAfterTicks(3));
    assertEquals(List.of(1, 1, 0), eventReadsPerTick, "only the tick at the newest reads none");
  }

  // An alert woken on insert gets no insert for events already committed behind its position, so
  // it asks for its own next tick rather than waiting for its fallback poll.
  @Test
  void aWokenAlertLeftBehindByItsBatchAsksForTheNextTickAtOnce() {
    events(1, 101, SMALL);
    position(0L);

    try (RecordingAlertWakes wakes = RecordingAlertWakes.install()) {
      followUpsRequested = wakes::requested;
      alert.withName(WORKFLOW_ALERT);
      assertEquals(List.of(100L, 101L, 101L), positionsAfterTicks(3));
    }

    assertEquals(List.of(1, 0, 0), followUpsPerTick, "only the tick left behind asks again");
  }

  @Test
  void aWokenAlertHeldAtAGapAsksForTheNextTickEachTime() {
    events(8, 8, SMALL);
    events(10, 10, SMALL);
    position(7L);

    try (RecordingAlertWakes wakes = RecordingAlertWakes.install()) {
      followUpsRequested = wakes::requested;
      alert.withName(WORKFLOW_ALERT);
      assertEquals(List.of(8L, 8L, 8L), positionsAfterTicks(3));
    }

    assertEquals(List.of(1, 1, 1), followUpsPerTick, "it looks again each second, as it polled");
  }

  @Test
  void anAlertNotWokenOnInsertKeepsItsPoll() {
    events(1, 101, SMALL);
    position(0L);

    try (RecordingAlertWakes wakes = RecordingAlertWakes.install()) {
      followUpsRequested = wakes::requested;
      assertEquals(List.of(100L, 101L), positionsAfterTicks(2));
    }

    assertEquals(List.of(0, 0), followUpsPerTick, "its own poll runs it again");
  }

  // Only the read right after the newest offset was taken can be skipped: an event committed after
  // it is read by a consumer that reads again in the same tick, as it was before.
  @Test
  void aConsumerThatReadsAgainInTheSameTickReadsTheTable() {
    events(1, 1, SMALL);
    position(1L);
    ReadingTwice consumer = new ReadingTwice(() -> events(2, 2, SMALL));

    tick(consumer, changeEventTable());

    assertEquals(List.of(0, 1), consumer.eventsPerRead, "the second read finds event 2");
  }

  private List<Long> positionsAfterTicks(int ticks) {
    ChangeEventDAO changeEvents = changeEventTable();
    List<Long> positions = new ArrayList<>();
    for (int tick = 0; tick < ticks; tick++) {
      long readsBefore = eventReads(changeEvents);
      int followUpsBefore = followUpsRequested.getAsInt();
      tick(new SilentConsumer(), changeEvents);
      eventReadsPerTick.add((int) (eventReads(changeEvents) - readsBefore));
      followUpsPerTick.add(followUpsRequested.getAsInt() - followUpsBefore);
      positions.add(storedPosition());
    }
    return positions;
  }

  private void tick(AbstractEventConsumer consumer, ChangeEventDAO changeEvents) {
    EventSubscriptionDAO rows = alertRowStore();
    CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.changeEventDAO()).thenReturn(changeEvents);
    when(dao.eventSubscriptionDAO()).thenReturn(rows);
    CollectionDAO serverDao = Entity.getCollectionDAO();
    Entity.setCollectionDAO(dao);
    try {
      ConsumerInternals.tick(consumer, alert, new AlertLedger(alert, Map.copyOf(alertRows)), null);
    } finally {
      Entity.setCollectionDAO(serverDao);
    }
  }

  private ChangeEventDAO changeEventTable() {
    ChangeEventDAO changeEvents = mock(ChangeEventDAO.class, CALLS_REAL_METHODS);
    when(changeEvents.getLatestOffset())
        .thenAnswer(ask -> changeEventBytes.isEmpty() ? 0L : changeEventBytes.lastKey());
    when(changeEvents.listSizesAfter(anyInt(), anyLong()))
        .thenAnswer(ask -> sizesAfter(ask.getArgument(0), ask.getArgument(1)));
    when(changeEvents.listByOffsets(anyList()))
        .thenAnswer(ask -> rowsAt(ask.<List<Long>>getArgument(0)));
    return changeEvents;
  }

  private List<ChangeEventSize> sizesAfter(int limit, long afterOffset) {
    return changeEventBytes.tailMap(afterOffset, false).entrySet().stream()
        .limit(limit)
        .map(row -> new ChangeEventSize(row.getKey(), row.getValue()))
        .toList();
  }

  private static List<ChangeEventRecord> rowsAt(List<Long> offsets) {
    return offsets.stream()
        .map(offset -> new ChangeEventRecord(offset, JsonUtils.pojoToJson(eventAt(offset))))
        .toList();
  }

  private static ChangeEvent eventAt(long offset) {
    return new ChangeEvent().withId(new UUID(0L, offset)).withEntityType(Entity.TABLE);
  }

  private static long eventReads(ChangeEventDAO changeEvents) {
    return mockingDetails(changeEvents).getInvocations().stream()
        .filter(call -> call.getMethod().getName().equals("listSizesAfter"))
        .count();
  }

  private EventSubscriptionDAO alertRowStore() {
    EventSubscriptionDAO rows = mock(EventSubscriptionDAO.class);
    when(rows.getSubscriberExtension(anyString(), anyString()))
        .thenAnswer(ask -> alertRows.get(ask.<String>getArgument(1)));
    when(rows.compareAndSetSubscriberExtension(anyString(), anyString(), any(), any()))
        .thenAnswer(
            ask -> compareAndSet(ask.getArgument(1), ask.getArgument(2), ask.getArgument(3)));
    when(rows.insertSubscriberExtensionIfAbsent(anyString(), anyString(), any(), any()))
        .thenAnswer(ask -> insertIfAbsent(ask.getArgument(1), ask.getArgument(3)));
    when(rows.deleteSubscriberExtension(anyString(), anyString()))
        .thenAnswer(ask -> alertRows.remove(ask.<String>getArgument(1)) == null ? 0 : 1);
    doAnswer(ask -> alertRows.put(ask.getArgument(1), ask.getArgument(3)))
        .when(rows)
        .upsertSubscriberExtension(anyString(), anyString(), any(), any());
    return rows;
  }

  private int compareAndSet(String key, String json, String expected) {
    boolean matches = Objects.equals(alertRows.get(key), expected);
    if (matches) {
      alertRows.put(key, json);
    }
    return matches ? 1 : 0;
  }

  private int insertIfAbsent(String key, String json) {
    return alertRows.putIfAbsent(key, json) == null ? 1 : 0;
  }

  private void events(long first, long last, long bytesEach) {
    for (long offset = first; offset <= last; offset++) {
      changeEventBytes.put(offset, bytesEach);
    }
  }

  private void position(long offset) {
    alertRows.put(
        LedgerKeys.POSITION,
        JsonUtils.pojoToJson(
            new EventSubscriptionOffset()
                .withCurrentOffset(offset)
                .withStartingOffset(0L)
                .withTimestamp(1L)));
  }

  private void gapWaitingAt(long offset, long since) {
    alertRows.put(
        LedgerKeys.GAP_WAIT,
        JsonUtils.pojoToJson(
            new AlertGapWait().withAtOffset(offset).withSince(since).withTimestamp(since)));
  }

  private long storedPosition() {
    return JsonUtils.readValue(alertRows.get(LedgerKeys.POSITION), EventSubscriptionOffset.class)
        .getCurrentOffset();
  }

  /** Reads twice in one tick, with an event committed between the two reads. */
  private static final class ReadingTwice extends AbstractEventConsumer {
    private final Runnable commitAnEvent;
    private final List<Integer> eventsPerRead = new ArrayList<>();

    ReadingTwice(Runnable commitAnEvent) {
      super(new DIContainer());
      this.commitAnEvent = commitAnEvent;
    }

    @Override
    public ResultList<ChangeEvent> pollEvents(long offset, long batchSize) {
      eventsPerRead.add(super.pollEvents(offset, batchSize).getData().size());
      commitAnEvent.run();
      ResultList<ChangeEvent> second = super.pollEvents(offset, batchSize);
      eventsPerRead.add(second.getData().size());
      return second;
    }

    @Override
    protected void handle(List<ChangeEvent> events) {
      // Nothing to deliver.
    }
  }

  /** An event consumer whose handling adds nothing: the position is what these tests watch. */
  private static final class SilentConsumer extends AbstractEventConsumer {
    SilentConsumer() {
      super(new DIContainer());
    }

    @Override
    protected void handle(List<ChangeEvent> events) {
      // Nothing to deliver.
    }
  }
}
