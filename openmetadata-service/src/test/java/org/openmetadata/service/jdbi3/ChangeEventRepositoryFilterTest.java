/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventRecord;
import org.openmetadata.service.jdbi3.ChangeEventRepository.Query;
import org.openmetadata.service.util.RestUtil;

class ChangeEventRepositoryFilterTest {
  private CollectionDAO.ChangeEventDAO dao;
  private ChangeEventRepository repository;

  @BeforeEach
  void setUp() {
    dao = mock(CollectionDAO.ChangeEventDAO.class);
    repository = new ChangeEventRepository(dao);
  }

  @Test
  void filteredListScansAcrossLeadingDeniedBatchesUntilLimit() {
    UUID allowed1 = UUID.randomUUID();
    UUID allowed2 = UUID.randomUUID();
    List<ChangeEventRecord> store =
        List.of(
            record(1, UUID.randomUUID()),
            record(2, UUID.randomUUID()),
            record(3, allowed1),
            record(4, UUID.randomUUID()),
            record(5, allowed2));
    stubDao(store);

    Set<UUID> permitted = Set.of(allowed1, allowed2);
    Query query =
        new Query(0L, Long.MAX_VALUE, List.of("table"), List.of(), List.of(), List.of(), 0L, 2);

    ResultList<ChangeEvent> result =
        repository.list(
            query,
            events -> events.stream().filter(e -> permitted.contains(e.getEntityId())).toList(),
            2);

    assertEquals(
        List.of(allowed1, allowed2),
        result.getData().stream().map(ChangeEvent::getEntityId).toList());
    assertEquals(2, result.getPaging().getTotal());
    assertNull(result.getPaging().getAfter());
  }

  @Test
  void filteredListTruncatesToLimitAndAdvancesCursorWithoutSkipping() {
    List<UUID> ids =
        List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    List<ChangeEventRecord> store =
        List.of(
            record(10, ids.get(0)),
            record(20, ids.get(1)),
            record(30, ids.get(2)),
            record(40, ids.get(3)));
    stubDao(store);

    Query firstQuery =
        new Query(0L, Long.MAX_VALUE, List.of("table"), List.of(), List.of(), List.of(), 0L, 2);
    ResultList<ChangeEvent> firstPage = repository.list(firstQuery, events -> events, 3);

    assertEquals(
        List.of(ids.get(0), ids.get(1)),
        firstPage.getData().stream().map(ChangeEvent::getEntityId).toList());
    assertNotNull(firstPage.getPaging().getAfter());
    assertEquals("20", RestUtil.decodeCursor(firstPage.getPaging().getAfter()));

    long nextOffset = Long.parseLong(RestUtil.decodeCursor(firstPage.getPaging().getAfter()));
    Query secondQuery =
        new Query(
            0L, Long.MAX_VALUE, List.of("table"), List.of(), List.of(), List.of(), nextOffset, 2);
    ResultList<ChangeEvent> secondPage = repository.list(secondQuery, events -> events, 3);

    assertEquals(
        List.of(ids.get(2), ids.get(3)),
        secondPage.getData().stream().map(ChangeEvent::getEntityId).toList());
    assertNull(secondPage.getPaging().getAfter());
  }

  @Test
  void filteredListStopsAtMaxFilterBatchesAndReturnsContinuationCursor() {
    List<ChangeEventRecord> store = new ArrayList<>();
    for (int i = 1; i <= ChangeEventRepository.MAX_FILTER_BATCHES * 2 + 1; i++) {
      store.add(record(i, UUID.randomUUID()));
    }
    stubDao(store);

    AtomicInteger filterCalls = new AtomicInteger();
    Query query =
        new Query(0L, Long.MAX_VALUE, List.of("table"), List.of(), List.of(), List.of(), 0L, 5);
    ResultList<ChangeEvent> page =
        repository.list(
            query,
            events -> {
              filterCalls.incrementAndGet();
              return List.of();
            },
            2);

    assertTrue(page.getData().isEmpty());
    assertEquals(0, page.getPaging().getTotal());
    assertEquals(ChangeEventRepository.MAX_FILTER_BATCHES, filterCalls.get());
    assertEquals(
        String.valueOf(ChangeEventRepository.MAX_FILTER_BATCHES * 2),
        RestUtil.decodeCursor(page.getPaging().getAfter()));
    verify(dao, times(ChangeEventRepository.MAX_FILTER_BATCHES))
        .listAfter(
            eq(EventType.ENTITY_CREATED), anyList(), anyLong(), anyLong(), anyLong(), anyInt());
  }

  @Test
  void filteredListStopsOnceItHasScannedTheEventBudget() {
    final List<ChangeEventRecord> store = new ArrayList<>();
    for (int i = 1; i <= ChangeEventRepository.MAX_FILTER_SCANNED_EVENTS * 2; i++) {
      store.add(record(i, UUID.randomUUID()));
    }
    stubDao(store);
    final AtomicInteger scanned = new AtomicInteger();
    final Query query =
        new Query(0L, Long.MAX_VALUE, List.of("table"), List.of(), List.of(), List.of(), 0L, 100);

    final ResultList<ChangeEvent> page =
        repository.list(
            query,
            events -> {
              scanned.addAndGet(events.size());
              return List.of();
            },
            400);

    assertTrue(page.getData().isEmpty());
    assertEquals(ChangeEventRepository.MAX_FILTER_SCANNED_EVENTS, scanned.get());
    assertEquals(
        String.valueOf(ChangeEventRepository.MAX_FILTER_SCANNED_EVENTS),
        RestUtil.decodeCursor(page.getPaging().getAfter()));
  }

  private void stubDao(List<ChangeEventRecord> store) {
    when(dao.listAfter(
            eq(EventType.ENTITY_CREATED), anyList(), anyLong(), anyLong(), anyLong(), anyInt()))
        .thenAnswer(
            invocation -> {
              long after = invocation.getArgument(4);
              int fetchLimit = invocation.getArgument(5);
              return store.stream().filter(r -> r.offset() > after).limit(fetchLimit).toList();
            });
    for (EventType type :
        List.of(
            EventType.ENTITY_UPDATED,
            EventType.ENTITY_RESTORED,
            EventType.ENTITY_DELETED,
            EventType.ENTITY_SOFT_DELETED)) {
      when(dao.listAfter(eq(type), anyList(), anyLong(), anyLong(), anyLong(), anyInt()))
          .thenReturn(List.of());
    }
  }

  private static ChangeEventRecord record(long offset, UUID entityId) {
    ChangeEvent event =
        new ChangeEvent()
            .withEntityId(entityId)
            .withEntityType("table")
            .withEventType(EventType.ENTITY_CREATED);
    return new ChangeEventRecord(offset, JsonUtils.pojoToJson(event));
  }
}
