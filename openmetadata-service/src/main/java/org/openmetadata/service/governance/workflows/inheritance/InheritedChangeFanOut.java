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

package org.openmetadata.service.governance.workflows.inheritance;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.jobs.BackgroundJob;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.EntityDAO.EntityIdFqnPair;
import org.openmetadata.service.jobs.BackgroundJobException;
import org.openmetadata.service.jobs.BackgroundJobTypes;
import org.openmetadata.service.jobs.JobHandler;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Starts the workflows of the entities under a changed parent that inherit the changed fields:
 * every workflow that starts from change events and listens to updates. Runs as durable background
 * jobs, one page
 * of entities each: a job queues the page's runs, then the job for the next page, so a parent with a
 * hundred thousand children never holds a thread and the change-event consumer is never held up.
 * A page a lost or stopped server left behind is requeued by the stale-job cleanup, and a page that
 * fails is retried, so the walk goes on.
 * ADR:2026-12-09-derived-task-assignees-follow-the-entity
 */
@Slf4j
public class InheritedChangeFanOut implements JobHandler {
  static final int PAGE_SIZE = 500;
  // While the engine still has this many runs queued, the next page waits, so a large parent's
  // children start at the pace the job executor drains them rather than as one burst.
  static final long MAX_QUEUED_RUNS = 2_000;
  static final long BACKOFF_MILLIS = 10_000;
  // Reading a page, and queueing the next, is tried this many times before the walk is given up.
  static final int MAX_ATTEMPTS = 5;

  /** One entity type under the parent and the fields it can inherit from it. */
  public record Scope(String entityType, List<String> fields) {}

  /**
   * A page to start: the parent, the types left to walk, and where the current type stopped. {@code
   * changedAt} is when the parent changed; null for a page queued before it was recorded, whose
   * children all start.
   */
  public record Args(
      String parentType,
      UUID parentId,
      String parentFqn,
      List<Scope> scopes,
      String afterHash,
      String updatedBy,
      String triggeringBot,
      int attempt,
      Long changedAt) {}

  /** Queues the first page when some workflow starts on what the change makes children inherit. */
  public static void startFor(final ParentChange change, final Long changedAt) {
    if (change.author().startsWorkflows()) {
      final List<Scope> scopes = scopesFor(change);
      if (!scopes.isEmpty()) {
        enqueue(
            new Args(
                change.entityType(),
                change.entityId(),
                change.entityFqn(),
                scopes,
                null,
                change.updatedBy(),
                change.author().triggeringBot(),
                0,
                changedAt),
            null);
      }
    }
  }

  // Types a workflow starts on for inherited changes, that inherit a changed field and, for a bot's
  // change, that a workflow listing the bot targets.
  static List<Scope> scopesFor(final ParentChange change) {
    final Set<String> startingTypes = GovernanceApprovalRegistry.inheritedChangeEntityTypes();
    final String bot = change.author().triggeringBot();
    return InheritedFields.reachableFrom(change.entityType(), change.inheritedFields())
        .entrySet()
        .stream()
        .filter(reached -> startingTypes.contains(reached.getKey()))
        .filter(
            reached ->
                bot == null || GovernanceApprovalRegistry.isTriggeringBotOf(reached.getKey(), bot))
        .map(reached -> new Scope(reached.getKey(), reached.getValue().stream().sorted().toList()))
        .sorted(Comparator.comparing(Scope::entityType))
        .toList();
  }

  @Override
  public void runJob(final BackgroundJob job) throws BackgroundJobException {
    final Args args = JsonUtils.convertValue(job.getJobArgs(), Args.class);
    try {
      runPage(args);
    } catch (RuntimeException e) {
      retryOrGiveUp(args, e);
    }
  }

  // The next page is queued only after this one's entities are started, each of them isolated, so a
  // page the stale-job cleanup runs again after a lost server queues the rest of the walk once.
  private static void runPage(final Args args) {
    final Scope scope = args.scopes().getFirst();
    final List<EntityIdFqnPair> page =
        Entity.getEntityRepository(scope.entityType())
            .getDao()
            .listDescendantsAfter(args.parentFqn(), args.afterHash(), PAGE_SIZE);
    final InheritedChange change =
        new InheritedChange(args.parentType(), args.parentId(), scope.fields());
    // A child created after the change took its values then; its own run judges them.
    final Set<UUID> createdAfter =
        ChildrenCreatedAfter.of(scope.entityType(), page, args.changedAt());
    page.stream()
        .filter(child -> !createdAfter.contains(child.id))
        .forEach(child -> startQuietly(scope.entityType(), child, change, args.triggeringBot()));
    next(args, page).ifPresent(InheritedChangeFanOut::queueNextPage);
  }

  // The page's entities have started, so a failure from here on must not run the page again: only
  // the queueing is retried, and the walk stops loudly if it never succeeds.
  private static void queueNextPage(final Args following) {
    RuntimeException failure = null;
    boolean queued = false;
    for (int attempt = 1; attempt <= MAX_ATTEMPTS && !queued; attempt++) {
      try {
        enqueue(following, nextRunAt());
        queued = true;
      } catch (RuntimeException e) {
        failure = e;
        LockSupport.parkNanos(TimeUnit.SECONDS.toNanos(attempt));
      }
    }
    if (!queued) {
      LOG.error(
          "Could not queue the next inherited-change page under {}; the walk stops at {}",
          following.parentFqn(),
          following.afterHash(),
          failure);
    }
  }

  // A page that could not be read is tried again later, before any of its entities started; after
  // the
  // last attempt the rest of the walk is given up, loudly.
  private static void retryOrGiveUp(final Args args, final RuntimeException failure) {
    if (args.attempt() + 1 < MAX_ATTEMPTS) {
      LOG.warn(
          "Inherited-change page under {} failed, retrying (attempt {}): {}",
          args.parentFqn(),
          args.attempt() + 1,
          failure.getMessage());
      enqueue(
          withPosition(args, args.scopes(), args.afterHash(), args.attempt() + 1),
          System.currentTimeMillis() + BACKOFF_MILLIS);
    } else {
      LOG.error(
          "Gave up starting the workflows of the entities under {} after {} attempts",
          args.parentFqn(),
          MAX_ATTEMPTS,
          failure);
    }
  }

  /**
   * The page after this one: the rest of the current type while the page was full, then the next
   * type from its start; none once every type is walked.
   */
  static Optional<Args> next(final Args args, final List<EntityIdFqnPair> page) {
    Optional<Args> next = Optional.empty();
    if (page.size() == PAGE_SIZE) {
      next =
          Optional.of(
              withPosition(
                  args, args.scopes(), FullyQualifiedName.buildHash(page.getLast().fqn), 0));
    } else if (args.scopes().size() > 1) {
      next =
          Optional.of(withPosition(args, args.scopes().subList(1, args.scopes().size()), null, 0));
    }
    return next;
  }

  private static Args withPosition(
      final Args args, final List<Scope> scopes, final String afterHash, final int attempt) {
    return new Args(
        args.parentType(),
        args.parentId(),
        args.parentFqn(),
        List.copyOf(scopes),
        afterHash,
        args.updatedBy(),
        args.triggeringBot(),
        attempt,
        args.changedAt());
  }

  private static void startQuietly(
      final String entityType,
      final EntityIdFqnPair child,
      final InheritedChange change,
      final String triggeringBot) {
    try {
      InheritedChangeDispatcher.start(entityType, child.id, child.fqn, change, triggeringBot);
    } catch (RuntimeException e) {
      // Isolation boundary: one entity that cannot be started must not stop the rest of the page.
      LOG.warn(
          "Could not start the workflows of {} {} on an inherited change: {}",
          entityType,
          child.fqn,
          e.getMessage(),
          e);
    }
  }

  // Null runs the page as soon as a worker is free; when the engine's queue cannot be counted, the
  // page waits as if it were full.
  private static Long nextRunAt() {
    Long runAt = System.currentTimeMillis() + BACKOFF_MILLIS;
    try {
      final long queued =
          WorkflowHandler.getInstance().getManagementService().createJobQuery().count();
      runAt = queued > MAX_QUEUED_RUNS ? runAt : null;
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not count the engine's queued runs; pacing the next page: {}", e.getMessage());
    }
    return runAt;
  }

  private static void enqueue(final Args args, final Long runAt) {
    Entity.getJobDAO()
        .insertJob(
            BackgroundJobTypes.INHERITED_CHANGE_FAN_OUT,
            new InheritedChangeFanOut(),
            JsonUtils.pojoToJson(args),
            args.updatedBy() != null ? args.updatedBy() : WorkflowEventConsumer.GOVERNANCE_BOT,
            runAt);
  }

  @Override
  public boolean sendStatusToWebSocket() {
    return false;
  }
}
