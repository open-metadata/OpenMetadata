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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.rdf.RdfTagUpdater;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.LineageUtil;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * The effects a {@link UnitOfWork} runs once it commits: search writes, lineage search writes, RDF
 * tags, cache invalidation and {@link PostCommitActionQueue} actions. Each collector keeps its own
 * thread-local, so its static entry point queues while a unit is open and runs at once when none
 * is.
 *
 * <p>A unit owns only the collectors it opened. One opened earlier (a CSV import holds the search
 * collector across many rows) keeps its owner: the unit rolls back only its own additions on a
 * replay and leaves the rest to that owner.
 *
 * <p>The cache collector keeps every attempt's keys and is drained whether the unit commits or not,
 * because a read inside the transaction may have cached a row the rollback undid
 * (ADR:2026-10-19-a-rolled-back-transaction-evicts-the-cache-keys-it-wrote).
 */
@Slf4j
final class AfterCommitEffects {

  /** Where each checkpointed collector stood. The cache collector de-duplicates and has none. */
  record Mark(int rdf, int lineage, int searchWrites, int postCommit) {}

  private boolean opened;
  private Mark entry;
  private boolean ownsRdf;
  private boolean ownsLineage;
  private boolean ownsSearch;
  private boolean ownsCache;
  private boolean ownsPostCommit;

  Mark mark() {
    return new Mark(
        RdfTagUpdater.checkpoint(),
        LineageUtil.checkpoint(),
        SearchRepository.searchWriteCheckpoint(),
        PostCommitActionQueue.checkpoint());
  }

  void rollbackTo(final Mark mark) {
    RdfTagUpdater.rollbackToCheckpoint(mark.rdf());
    LineageUtil.rollbackToCheckpoint(mark.lineage());
    SearchRepository.rollbackSearchWriteToCheckpoint(mark.searchWrites());
    PostCommitActionQueue.rollbackToCheckpoint(mark.postCommit());
  }

  /** First attempt: open every collector not already open. A replay drops the last attempt's. */
  void reopenForAttempt() {
    if (opened) {
      rollbackTo(entry);
    } else {
      entry = mark();
      ownsRdf = RdfTagUpdater.beginDeferral();
      ownsLineage = LineageUtil.beginLineageDeferral();
      ownsSearch = SearchRepository.beginSearchWriteDeferral();
      ownsCache = EntityRepository.beginCacheInvalidationDeferral();
      ownsPostCommit = PostCommitActionQueue.begin();
      opened = true;
    }
  }

  void finish(final boolean committed) {
    if (committed) {
      drain();
    } else {
      discard();
    }
  }

  /**
   * Cache first, so the next read rebuilds from the database, then RDF, lineage, search and the
   * queued actions. Every owned thread-local is removed up front and each step is guarded, so one
   * failing step never strands a later collector on a pooled request thread.
   */
  private void drain() {
    final List<Runnable> rdf = ownsRdf ? RdfTagUpdater.drainDeferredToList() : List.of();
    final List<LineageUtil.DeferredLineageEsWrite> lineage =
        ownsLineage ? LineageUtil.drainLineageDeferred() : List.of();
    final List<SearchRepository.DeferredSearchWrite> search =
        ownsSearch ? SearchRepository.drainSearchWriteDeferred() : List.of();
    final List<Runnable> postCommit = ownsPostCommit ? PostCommitActionQueue.drain() : List.of();
    if (ownsCache) {
      runGuarded(EntityRepository::drainCacheInvalidations);
    }
    runGuarded(() -> RdfTagUpdater.runDeferredClosures(rdf));
    runGuarded(() -> LineageUtil.runDeferred(lineage));
    runGuarded(() -> runSearchWrites(search));
    runGuarded(() -> PostCommitActionQueue.run(postCommit));
  }

  private void discard() {
    if (ownsRdf) {
      RdfTagUpdater.clearDeferred();
    }
    if (ownsLineage) {
      LineageUtil.clearLineageDeferred();
    }
    if (ownsSearch) {
      SearchRepository.clearSearchWriteDeferred();
    }
    if (ownsPostCommit) {
      PostCommitActionQueue.clear();
    }
    if (ownsCache) {
      runGuarded(EntityRepository::drainCacheInvalidations);
    }
  }

  private static void runGuarded(final Runnable step) {
    try {
      step.run();
    } catch (Exception e) {
      LOG.error("After-commit effect failed", e);
    }
  }

  /**
   * The committed rows are the source of truth, so a failed search write that names its entity is
   * enqueued for a rebuild instead of lost. One with no locator already enqueued itself.
   */
  private static void runSearchWrites(final List<SearchRepository.DeferredSearchWrite> writes) {
    for (SearchRepository.DeferredSearchWrite write : writes) {
      try {
        write.run();
      } catch (Exception e) {
        enqueueSearchRetry(write, e);
      }
    }
  }

  private static void enqueueSearchRetry(
      final SearchRepository.DeferredSearchWrite write, final Exception failure) {
    LOG.warn(
        "Deferred search write {} failed for {}; enqueuing retry",
        write.operation(),
        write.entityType(),
        failure);
    if (write.entityId() != null || !nullOrEmpty(write.entityFqn())) {
      SearchIndexRetryQueue.enqueue(
          write.entityId(),
          write.entityFqn(),
          write.entityType() == null ? "" : write.entityType(),
          SearchIndexRetryQueue.failureReason(write.operation(), failure));
    }
  }
}
