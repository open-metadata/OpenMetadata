package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import com.fasterxml.jackson.core.type.TypeReference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;

/**
 * Keeps this server's view of the running reindex's staged indexes current, so its live writes
 * reach them as well as the live indexes, whichever server coordinates the run. A server that only
 * wrote to the live index lost every edit it took during a run once promotion deleted that index.
 * If the job cannot be read, the routing set here expires by itself.
 * ADR:2026-12-16-live-writes-reach-both-the-live-and-the-staged-index-on-every-server
 */
@Slf4j
final class StagedIndexRoutingRefresher {
  static final long REFRESH_INTERVAL_MILLIS = 5_000;
  private static final List<String> BUILDING_STATUSES =
      List.of(
          IndexJobStatus.READY.name(),
          IndexJobStatus.RUNNING.name(),
          IndexJobStatus.PROMOTING.name(),
          IndexJobStatus.STOPPING.name());

  private final CollectionDAO collectionDAO;
  private final SearchRepository searchRepository;
  private ScheduledExecutorService scheduler;

  StagedIndexRoutingRefresher(CollectionDAO collectionDAO, SearchRepository searchRepository) {
    this.collectionDAO = collectionDAO;
    this.searchRepository = searchRepository;
  }

  synchronized void start() {
    if (scheduler == null) {
      scheduler =
          Executors.newSingleThreadScheduledExecutor(
              Thread.ofPlatform().daemon().name("reindex-staged-routing").factory());
      scheduler.scheduleWithFixedDelay(
          this::refresh, 0, REFRESH_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
    }
  }

  synchronized void stop() {
    if (scheduler != null) {
      scheduler.shutdownNow();
      scheduler = null;
    }
  }

  void refresh() {
    try {
      searchRepository.syncClusterStagedIndices(stagedIndexesOfRunningJob());
    } catch (Exception e) {
      LOG.warn("Could not read the running reindex's staged indexes: {}", e.getMessage());
    }
  }

  /** The newest building job's {@code entityType -> staged index}, or empty when none runs. */
  Map<String, String> stagedIndexesOfRunningJob() {
    for (CollectionDAO.SearchIndexJobDAO.SearchIndexJobRecord job :
        collectionDAO.searchIndexJobDAO().findByStatuses(BUILDING_STATUSES)) {
      String json = job.stagedIndexMapping();
      if (json != null && !json.isBlank()) {
        Map<String, String> mapping = JsonUtils.readValue(json, new TypeReference<>() {});
        if (mapping != null && !mapping.isEmpty()) {
          return mapping;
        }
      }
    }
    return Map.of();
  }
}
