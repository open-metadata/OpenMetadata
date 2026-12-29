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

import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.EventType.ENTITY_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_RESTORED;
import static org.openmetadata.schema.type.EventType.ENTITY_SOFT_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;

import com.google.common.annotations.VisibleForTesting;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.UnaryOperator;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventRecord;

@Repository
public class ChangeEventRepository {
  // A filtered page refills from the following events as a listing does, up to 5 reads or 1000
  // scanned events, then returns short
  // (ADR:2026-12-23-the-change-event-feed-returns-only-events-of-entities-the-caller-may-view).
  static final int MAX_FILTER_BATCHES = 5;
  static final int MAX_FILTER_SCANNED_EVENTS = 1000;
  private static final int MIN_FILTER_BATCH_SIZE = 100;
  private static final int MAX_FILTER_BATCH_SIZE = 1000;
  private final CollectionDAO.ChangeEventDAO dao;

  public ChangeEventRepository() {
    this(Entity.getCollectionDAO().changeEventDAO());
    Entity.setChangeEventRepository(this);
  }

  @VisibleForTesting
  ChangeEventRepository(CollectionDAO.ChangeEventDAO dao) {
    this.dao = dao;
  }

  public record Query(
      long timestamp,
      long endTs,
      List<String> entityCreatedList,
      List<String> entityUpdatedList,
      List<String> entityRestoredList,
      List<String> entityDeletedList,
      long afterOffset,
      int limit) {}

  public ResultList<ChangeEvent> list(
      long timestamp,
      long endTs,
      List<String> entityCreatedList,
      List<String> entityUpdatedList,
      List<String> entityRestoredList,
      List<String> entityDeletedList,
      long afterOffset,
      int limit) {
    return list(
        new Query(
            timestamp,
            endTs,
            entityCreatedList,
            entityUpdatedList,
            entityRestoredList,
            entityDeletedList,
            afterOffset,
            limit),
        null);
  }

  /**
   * Lists change events starting after {@code query.afterOffset()}, optionally scanning bounded
   * batches through {@code filter} so denied events do not starve or break cursor pagination.
   */
  public ResultList<ChangeEvent> list(Query query, UnaryOperator<List<ChangeEvent>> filter) {
    return list(query, filter, filterBatchSize(query.limit()));
  }

  @VisibleForTesting
  ResultList<ChangeEvent> list(
      Query query, UnaryOperator<List<ChangeEvent>> filter, int batchLimit) {
    ResultList<ChangeEvent> result;
    if (filter == null) {
      Page page = fetchMergedPage(query, query.afterOffset(), query.limit());
      List<ChangeEvent> events = deserializeEvents(page.records());
      result = new ResultList<>(events, null, page.afterCursor(), events.size());
    } else {
      result = listFiltered(query, filter, batchLimit);
    }
    return result;
  }

  private ResultList<ChangeEvent> listFiltered(
      Query query, UnaryOperator<List<ChangeEvent>> filter, int batchLimit) {
    List<FilteredEvent> collected = new ArrayList<>();
    long cursorOffset = query.afterOffset();
    String rawAfterCursor = null;
    int scanned = 0;
    for (int batch = 0;
        batch < MAX_FILTER_BATCHES
            && scanned < MAX_FILTER_SCANNED_EVENTS
            && collected.size() < query.limit();
        batch++) {
      Page page =
          fetchMergedPage(
              query, cursorOffset, Math.min(batchLimit, MAX_FILTER_SCANNED_EVENTS - scanned));
      scanned += page.records().size();
      collected.addAll(filterBatch(page.records(), filter));
      rawAfterCursor = page.afterCursor();
      if (rawAfterCursor == null) {
        break;
      }
      cursorOffset = Long.parseLong(rawAfterCursor);
    }
    return buildFilteredResult(collected, query.limit(), rawAfterCursor);
  }

  private ResultList<ChangeEvent> buildFilteredResult(
      List<FilteredEvent> collected, int limit, String rawAfterCursor) {
    boolean truncated = collected.size() > limit;
    List<FilteredEvent> pageEvents =
        truncated ? new ArrayList<>(collected.subList(0, limit)) : collected;
    List<ChangeEvent> events = pageEvents.stream().map(FilteredEvent::event).toList();
    String afterCursor = resolveFilteredCursor(truncated, pageEvents, rawAfterCursor);
    return new ResultList<>(events, null, afterCursor, events.size());
  }

  private static String resolveFilteredCursor(
      boolean truncated, List<FilteredEvent> pageEvents, String rawAfterCursor) {
    String cursor;
    if (truncated && !pageEvents.isEmpty()) {
      cursor = String.valueOf(pageEvents.getLast().offset());
    } else {
      cursor = rawAfterCursor;
    }
    return cursor;
  }

  private List<FilteredEvent> filterBatch(
      List<ChangeEventRecord> records, UnaryOperator<List<ChangeEvent>> filter) {
    List<FilteredEvent> kept = new ArrayList<>();
    if (!records.isEmpty()) {
      IdentityHashMap<ChangeEvent, Long> offsets = new IdentityHashMap<>(records.size());
      List<ChangeEvent> batch = new ArrayList<>(records.size());
      for (ChangeEventRecord record : records) {
        ChangeEvent event = JsonUtils.readValue(record.json(), ChangeEvent.class);
        offsets.put(event, record.offset());
        batch.add(event);
      }
      for (ChangeEvent visible : filter.apply(batch)) {
        Long offset = offsets.get(visible);
        if (offset != null) {
          kept.add(new FilteredEvent(offset, visible));
        }
      }
    }
    return kept;
  }

  private Page fetchMergedPage(Query query, long afterOffset, int limit) {
    int fetchLimit = limit + 1;
    List<ChangeEventRecord> records = new ArrayList<>();
    records.addAll(
        dao.listAfter(
            ENTITY_CREATED,
            query.entityCreatedList(),
            query.timestamp(),
            query.endTs(),
            afterOffset,
            fetchLimit));
    records.addAll(
        dao.listAfter(
            ENTITY_UPDATED,
            query.entityUpdatedList(),
            query.timestamp(),
            query.endTs(),
            afterOffset,
            fetchLimit));
    records.addAll(
        dao.listAfter(
            ENTITY_RESTORED,
            query.entityRestoredList(),
            query.timestamp(),
            query.endTs(),
            afterOffset,
            fetchLimit));
    records.addAll(
        dao.listAfter(
            ENTITY_DELETED,
            query.entityDeletedList(),
            query.timestamp(),
            query.endTs(),
            afterOffset,
            fetchLimit));
    records.addAll(
        dao.listAfter(
            ENTITY_SOFT_DELETED,
            query.entityDeletedList(),
            query.timestamp(),
            query.endTs(),
            afterOffset,
            fetchLimit));
    return mergePage(records, limit);
  }

  private static List<ChangeEvent> deserializeEvents(List<ChangeEventRecord> records) {
    List<ChangeEvent> events = new ArrayList<>(records.size());
    for (ChangeEventRecord record : records) {
      events.add(JsonUtils.readValue(record.json(), ChangeEvent.class));
    }
    return events;
  }

  private static int filterBatchSize(int limit) {
    return Math.min(Math.max(limit, MIN_FILTER_BATCH_SIZE), MAX_FILTER_BATCH_SIZE);
  }

  private record FilteredEvent(long offset, ChangeEvent event) {}

  record Page(List<ChangeEventRecord> records, String afterCursor) {}

  // Sort merged pages by offset, keep the first `limit`, cursor = last kept offset (raw; ResultList
  // base64-encodes it into paging.after).
  static Page mergePage(List<ChangeEventRecord> records, int limit) {
    records.sort(Comparator.comparingLong(ChangeEventRecord::offset));
    boolean hasMore = records.size() > limit;
    List<ChangeEventRecord> page = hasMore ? new ArrayList<>(records.subList(0, limit)) : records;
    String afterCursor =
        hasMore && !page.isEmpty() ? String.valueOf(page.getLast().offset()) : null;
    return new Page(page, afterCursor);
  }

  @Transaction
  public void insert(ChangeEvent event) {
    dao.insert(JsonUtils.pojoToJson(event));
  }

  @Transaction
  public void deleteAll(String entityType) {
    dao.deleteAll(entityType);
  }
}
