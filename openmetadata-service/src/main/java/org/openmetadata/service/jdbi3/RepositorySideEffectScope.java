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
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.rdf.RdfTagUpdater;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.LineageUtil;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Keeps external effects outside the SQL handle and discards effects from rolled-back attempts. Cache
 * evictions are the exception: every key any attempt wrote is evicted once the transaction ends,
 * because a read inside it may have cached a row the rollback undid
 * (ADR:2026-10-19-a-rolled-back-transaction-evicts-the-cache-keys-it-wrote).
 */
@Slf4j
final class RepositorySideEffectScope {
  private boolean opened;
  private boolean ownsRdf;
  private boolean ownsLineage;
  private boolean ownsSearch;
  private boolean ownsCache;
  private boolean ownsPostCommit;
  private int rdfCheckpoint;
  private int lineageCheckpoint;
  private int searchCheckpoint;
  private int postCommitCheckpoint;

  void reopenForAttempt() {
    if (opened) {
      resetForReplay();
    } else {
      openCollectors();
      opened = true;
    }
  }

  private void openCollectors() {
    rdfCheckpoint = RdfTagUpdater.checkpoint();
    lineageCheckpoint = LineageUtil.checkpoint();
    searchCheckpoint = SearchRepository.searchWriteCheckpoint();
    postCommitCheckpoint = PostCommitActionQueue.checkpoint();
    ownsRdf = RdfTagUpdater.beginDeferral();
    ownsLineage = LineageUtil.beginLineageDeferral();
    ownsSearch = SearchRepository.beginSearchWriteDeferral();
    ownsCache = EntityRepository.beginCacheInvalidationDeferral();
    ownsPostCommit = PostCommitActionQueue.begin();
  }

  private void resetForReplay() {
    resetRdf();
    resetLineage();
    resetSearch();
    resetPostCommit();
  }

  private void resetRdf() {
    if (ownsRdf) {
      RdfTagUpdater.clearDeferred();
      RdfTagUpdater.beginDeferral();
    } else {
      RdfTagUpdater.rollbackToCheckpoint(rdfCheckpoint);
    }
  }

  private void resetLineage() {
    if (ownsLineage) {
      LineageUtil.clearLineageDeferred();
      LineageUtil.beginLineageDeferral();
    } else {
      LineageUtil.rollbackToCheckpoint(lineageCheckpoint);
    }
  }

  private void resetSearch() {
    if (ownsSearch) {
      SearchRepository.clearSearchWriteDeferred();
      SearchRepository.beginSearchWriteDeferral();
    } else {
      SearchRepository.rollbackSearchWriteToCheckpoint(searchCheckpoint);
    }
  }

  private void resetPostCommit() {
    if (ownsPostCommit) {
      PostCommitActionQueue.clear();
      PostCommitActionQueue.begin();
    } else {
      PostCommitActionQueue.rollbackToCheckpoint(postCommitCheckpoint);
    }
  }

  void finish(final boolean committed) {
    try {
      if (committed) {
        drain();
      } else {
        clear();
      }
    } catch (RuntimeException failure) {
      // The transaction's outcome is already decided. A caller must not see a committed write
      // reported as failed, or a rolled-back one reported as something other than its own error.
      LOG.error(
          "Publishing a unit's effects after {} failed",
          committed ? "commit" : "rollback",
          failure);
      // A failure part-way through detaching leaves the later collectors open on this pooled
      // thread, where the next request would defer its effects into them and never publish them.
      runGuarded(this::clear);
    }
  }

  private void drain() {
    // Detach every collector before any external call can fail or re-enter a repository.
    final List<Runnable> rdf = ownsRdf ? RdfTagUpdater.drainDeferredToList() : List.of();
    final List<LineageUtil.DeferredLineageEsWrite> lineage =
        ownsLineage ? LineageUtil.drainLineageDeferred() : List.of();
    final List<SearchRepository.DeferredSearchWrite> search =
        ownsSearch ? SearchRepository.drainSearchWriteDeferred() : List.of();
    final List<Runnable> actions = ownsPostCommit ? PostCommitActionQueue.drain() : List.of();
    if (ownsCache) {
      runGuarded(EntityRepository::drainCacheInvalidations);
    }
    runGuarded(() -> RdfTagUpdater.runDeferredClosures(rdf));
    runGuarded(() -> runLineageWrites(lineage));
    runGuarded(() -> runSearchWrites(search));
    runGuarded(() -> PostCommitActionQueue.run(actions));
  }

  private void clear() {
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

  private static void runSearchWrites(final List<SearchRepository.DeferredSearchWrite> writes) {
    for (final SearchRepository.DeferredSearchWrite write : writes) {
      try {
        write.run();
      } catch (RuntimeException failure) {
        enqueueSearchWriteRetry(write, failure);
      }
    }
  }

  private static void enqueueSearchWriteRetry(
      final SearchRepository.DeferredSearchWrite write, final RuntimeException failure) {
    LOG.warn(
        "Deferred search write {} of {} failed; enqueuing retry",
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

  private static void runLineageWrites(final List<LineageUtil.DeferredLineageEsWrite> writes) {
    for (final LineageUtil.DeferredLineageEsWrite write : writes) {
      try {
        write.run();
      } catch (RuntimeException failure) {
        enqueueLineageRetry(write.toEntity(), failure);
      }
    }
  }

  private static void enqueueLineageRetry(
      final EntityReference toEntity, final RuntimeException failure) {
    LOG.warn("Deferred lineage search write failed; enqueuing retry", failure);
    if (toEntity != null) {
      SearchIndexRetryQueue.enqueue(
          toEntity.getId() != null ? toEntity.getId().toString() : null,
          toEntity.getFullyQualifiedName(),
          toEntity.getType(),
          SearchIndexRetryQueue.failureReason("lineage", failure));
    }
  }

  private static void runGuarded(final Runnable drainStep) {
    try {
      drainStep.run();
    } catch (RuntimeException exception) {
      LOG.error("Post-commit deferral drain step failed", exception);
    }
  }
}
