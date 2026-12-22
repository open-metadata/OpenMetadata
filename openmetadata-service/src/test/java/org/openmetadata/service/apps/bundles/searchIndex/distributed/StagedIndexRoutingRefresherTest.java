package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexJobDAO.SearchIndexJobRecord;
import org.openmetadata.service.search.SearchRepository;

class StagedIndexRoutingRefresherTest {

  private final CollectionDAO collectionDAO = mock(CollectionDAO.class);
  private final CollectionDAO.SearchIndexJobDAO jobDAO =
      mock(CollectionDAO.SearchIndexJobDAO.class);
  private final SearchRepository searchRepository = mock(SearchRepository.class);
  private final StagedIndexRoutingRefresher refresher =
      new StagedIndexRoutingRefresher(collectionDAO, searchRepository);

  @BeforeEach
  void setUp() {
    when(collectionDAO.searchIndexJobDAO()).thenReturn(jobDAO);
  }

  @Test
  void everyServerRoutesToTheStagedIndexesTheRunningJobRecorded() {
    when(jobDAO.findByStatuses(List.of("READY", "RUNNING", "PROMOTING", "STOPPING")))
        .thenReturn(
            List.of(
                job(null),
                job("{\"table\":\"table_search_index_rebuild_1\"}"),
                job("{\"user\":\"user_search_index_rebuild_0\"}")));

    refresher.refresh();

    verify(searchRepository)
        .syncClusterStagedIndices(Map.of("table", "table_search_index_rebuild_1"));
  }

  @Test
  void routingIsClearedOnceNoJobIsBuildingIndexes() {
    when(jobDAO.findByStatuses(anyList())).thenReturn(List.of());

    refresher.refresh();

    verify(searchRepository).syncClusterStagedIndices(Map.of());
  }

  @Test
  void aJobThatCannotBeReadLeavesTheLastRoutingToExpire() {
    when(jobDAO.findByStatuses(anyList())).thenThrow(new IllegalStateException("db down"));

    refresher.refresh();

    verify(searchRepository, never()).syncClusterStagedIndices(anyMap());
  }

  private static SearchIndexJobRecord job(String stagedIndexMapping) {
    long now = System.currentTimeMillis();
    return new SearchIndexJobRecord(
        UUID.randomUUID().toString(),
        "RUNNING",
        "{}",
        null,
        stagedIndexMapping,
        10,
        0,
        0,
        0,
        "{}",
        "admin",
        now,
        now,
        null,
        now,
        null,
        null,
        1);
  }
}
