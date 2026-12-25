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

package org.openmetadata.service.context.review;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.GOVERNANCE_BOT;

import jakarta.ws.rs.BadRequestException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryDispute;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MemoryConflictReviewPayload;
import org.openmetadata.schema.type.MemoryConflictReviewResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.context.center.ArchivedWithSources;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Applies the decision of a memory conflict review task, as the person who decided it. Being able
 * to resolve the task authorizes the decision about the reviewed memory; superseding a disputed
 * memory additionally needs the right to read and supersede it directly. Every check runs before
 * the first write, so a refusal leaves both memories as they were and the task open, except one:
 * after an approval refused because another decision replaced a disputed memory, the review is
 * pointed at the replacing memory ({@link ReplacedSinceDetection}). A write that fails later leaves
 * the task open for a retry, which converges.
 */
@Slf4j
public final class MemoryConflictResolution {

  static final String NOT_A_MEMORY = "A memory conflict review must be about a context memory";
  static final String DECIDE_TO_END_REVIEW =
      "Approve or reject this memory conflict review: it closes by itself once its memory leaves"
          + " review";
  static final String INVALID_COMPARISON = "Invalid memory conflict review resolution: %s";
  static final String CHANGED_WHILE_DECIDING =
      "A memory in this review changed while it was being decided; reload it and decide again";
  static final String MAY_NOT_READ_DISPUTED =
      "User '%s' may not supersede a disputed memory they cannot read";
  static final String DISPUTED_IN_THE_ARCHIVE =
      "A memory this review disputes is in the Archive; restore its document to decide the review";
  static final String REPLACED_IN_THE_ARCHIVE =
      "A memory that replaced one this review disputes is in the Archive; restore its document to"
          + " decide the review";
  private static final String DISPUTED_FIELDS =
      ContextMemoryVisibility.guardFields(Entity.CONTEXT_MEMORY, "owners");

  enum Verdict {
    APPROVE,
    REJECT
  }

  private static final Map<TaskResolutionType, Verdict> VERDICTS =
      Map.of(
          TaskResolutionType.Approved, Verdict.APPROVE,
          TaskResolutionType.AutoApproved, Verdict.APPROVE,
          TaskResolutionType.Rejected, Verdict.REJECT,
          TaskResolutionType.AutoRejected, Verdict.REJECT);

  /**
   * The memory whose review this thread is deciding. Its own writes take it out of review and must
   * not close the task they resolve; every other write that does, a governance workflow's included,
   * must.
   */
  private static final ThreadLocal<UUID> DECIDING = new ThreadLocal<>();

  private MemoryConflictResolution() {}

  /**
   * Refuses an approval over a claim another decision replaced. The refusal undoes the transaction
   * that resolves the task, so whoever opened it calls {@link #pointReview} once it has ended.
   */
  public static final class ReplacedSinceDetection extends PreconditionFailedException {
    private final transient Runnable pointReview;

    private ReplacedSinceDetection(Runnable pointReview) {
      super(MemoryConflictDecision.REPLACED_SINCE_DETECTION);
      this.pointReview = pointReview;
    }

    /** Points the review at the replacing memory, so the next decision compares it. */
    public void pointReview() {
      pointReview.run();
    }
  }

  static boolean isDeciding(UUID memoryId) {
    return memoryId != null && memoryId.equals(DECIDING.get());
  }

  static void whileDeciding(UUID memoryId, Runnable writes) {
    DECIDING.set(memoryId);
    try {
      writes.run();
    } finally {
      DECIDING.remove();
    }
  }

  public static boolean decides(Task task) {
    return task.getType() == MemoryConflictReviewTasks.TASK_TYPE;
  }

  /** Other resolutions, such as cancelling the task, leave the memories as they are. */
  static Optional<Verdict> verdictOf(TaskResolutionType resolution) {
    return Optional.ofNullable(resolution).map(VERDICTS::get);
  }

  /**
   * Decides the review. {@code resolvedPayload}, when sent, is the {@link
   * MemoryConflictReviewResolution} naming what the reviewer compared.
   */
  public static void decide(
      Task task,
      TaskResolutionType resolution,
      String comment,
      String user,
      Object resolvedPayload) {
    Optional<Verdict> verdict = verdictOf(resolution);
    if (verdict.isEmpty()) {
      requireReviewEnded(task);
    }
    MemoryConflictReviewResolution comparison = comparisonOf(resolvedPayload);
    verdict.ifPresent(decided -> apply(decided, task, new Decision(comment, user, comparison)));
  }

  /** Who decided, why, and what they compared before deciding. */
  private record Decision(String comment, String user, MemoryConflictReviewResolution comparison) {}

  private static MemoryConflictReviewResolution comparisonOf(Object resolvedPayload) {
    try {
      return resolvedPayload == null
          ? null
          : JsonUtils.convertValue(resolvedPayload, MemoryConflictReviewResolution.class);
    } catch (IllegalArgumentException invalid) {
      throw new BadRequestException(String.format(INVALID_COMPARISON, invalid.getMessage()));
    }
  }

  /**
   * While its memory is held for conflicts the review is the only way out of review, so it ends by
   * a decision, not by closing it; the server closes it once the memory leaves review.
   */
  public static void requireReviewEnded(Task task) {
    boolean isHeld = false;
    try {
      isHeld = MemoryConflictReviewTasks.isHeldForConflicts(reviewedMemory(task));
    } catch (EntityNotFoundException deleted) {
      LOG.debug("[MemoryConflictReview] the memory of task {} is gone", task.getId(), deleted);
    }
    if (isHeld) {
      throw new BadRequestException(DECIDE_TO_END_REVIEW);
    }
  }

  private static void apply(Verdict verdict, Task task, Decision decision) {
    ContextMemory reviewed = reviewedMemory(task);
    List<MemoryDispute> disputes = disputesOf(task, reviewed);
    Map<UUID, ContextMemory> stored = storedDisputed(disputes);
    Map<UUID, ContextMemory> disputed = stillDisputed(stored, archivedWithSources()::isMarked);
    requireNoneArchived(disputed.values());
    if (verdict == Verdict.APPROVE) {
      requireNoLaterValue(reviewed, disputes, stored, decision.user());
    }
    MemoryConflictDecision.requireComparedAsIs(decision.comparison(), reviewed, disputes, disputed);
    List<MemoryChange> changes =
        verdict == Verdict.APPROVE
            ? MemoryConflictDecision.approve(
                reviewed, disputes, readable(disputed, decision.user()))
            : MemoryConflictDecision.reject(reviewed, decision.comment());
    changes.stream()
        .filter(change -> !change.before().getId().equals(reviewed.getId()))
        .forEach(change -> requireMaySupersede(change, decision.user()));
    writeTogether(reviewed, changes, decision.user());
    LOG.info(
        "[MemoryConflictReview] {} decided {} for memory {}",
        decision.user(),
        verdict,
        reviewed.getId());
  }

  /**
   * Approving over a claim another decision replaced since detection would leave two values
   * Approved, so the decision is refused. When the person deciding may read the value that replaced
   * it, the review is then pointed at it, written as that person, so they compare it; otherwise
   * nothing is written and the memory needs a requeue. The chain starts at every disputed memory
   * still stored: one a person deleted after another decision replaced it takes nothing back.
   */
  private static void requireNoLaterValue(
      ContextMemory reviewed,
      List<MemoryDispute> disputes,
      Map<UUID, ContextMemory> stored,
      String user) {
    Map<UUID, ContextMemory> later =
        reviewed.getEntityStatus() == ContextMemoryStatus.DRAFT
            ? laterValuesInUse(
                MemoryConflictDecision.laterValues(
                    reviewed, stored, MemoryConflictResolution::live),
                archivedWithSources()::isMarked)
            : Map.of();
    if (!later.isEmpty()) {
      if (later.values().stream().allMatch(value -> mayBeNamedBy(value, user))) {
        List<MemoryDispute> repointed = MemoryConflictDecision.repointed(disputes, later, now());
        throw new ReplacedSinceDetection(() -> repoint(reviewed, repointed, user));
      }
      throw new PreconditionFailedException(MemoryConflictDecision.REPLACED_OUT_OF_SIGHT);
    }
  }

  /**
   * The later values a decision must weigh. One a person deleted is gone, as a disputed memory a
   * person deleted is; one archived with its document comes back in its stage when the document is
   * restored, so the decision waits, as it does for a disputed memory in the Archive.
   */
  static Map<UUID, ContextMemory> laterValuesInUse(
      Map<UUID, ContextMemory> later, Predicate<UUID> archivedWithSources) {
    Map<UUID, ContextMemory> kept = stillDisputed(later, archivedWithSources);
    if (kept.values().stream().anyMatch(value -> Boolean.TRUE.equals(value.getDeleted()))) {
      throw TaskStateConflictException.of(REPLACED_IN_THE_ARCHIVE);
    }
    return kept;
  }

  /**
   * The dispute is written as the person deciding, so they must be able to read the value it
   * names; its other readers see its title, as for any dispute.
   */
  private static boolean mayBeNamedBy(ContextMemory value, String user) {
    return ContextMemoryVisibility.isVisibleToUser(
        value, user, SubjectContext.getSubjectContext(user).isAdmin());
  }

  private static void repoint(ContextMemory reviewed, List<MemoryDispute> disputes, String user) {
    write(
        new MemoryChange(
            reviewed, JsonUtils.deepCopy(reviewed, ContextMemory.class).withDisputes(disputes)),
        user);
  }

  private static long now() {
    return System.currentTimeMillis();
  }

  /** Archived ones included, so a replacement chain is followed through the Archive. */
  private static Optional<ContextMemory> live(UUID memoryId) {
    Optional<ContextMemory> memory = Optional.empty();
    try {
      memory =
          Optional.of(
              Entity.getEntity(Entity.CONTEXT_MEMORY, memoryId, DISPUTED_FIELDS, Include.ALL));
    } catch (EntityNotFoundException deleted) {
      LOG.debug("[MemoryConflictReview] replacing memory {} is gone", memoryId, deleted);
    }
    return memory;
  }

  /**
   * A decision writes two memories or more, and a later write can still be refused, by a
   * concurrent edit or a check only the write path makes; the writes commit together or not at
   * all, so a refusal leaves both memories as they were and the review open.
   */
  private static void writeTogether(
      ContextMemory reviewed, List<MemoryChange> changes, String user) {
    memoryRepository()
        .executeInTransaction(
            () -> {
              whileDeciding(reviewed.getId(), () -> changes.forEach(change -> write(change, user)));
              return changes.size();
            });
  }

  /**
   * A memory archived with its document comes back in its stage when the document is restored, so
   * a decision taken without it would leave two contradictory memories in use; it waits until then.
   */
  static void requireNoneArchived(Collection<ContextMemory> disputed) {
    if (disputed.stream().anyMatch(memory -> Boolean.TRUE.equals(memory.getDeleted()))) {
      throw TaskStateConflictException.of(DISPUTED_IN_THE_ARCHIVE);
    }
  }

  /**
   * A direct PATCH checks a memory's visibility before its policy, and a refusal names the memory
   * it refuses, so an approval reads only Approved disputed memories the resolver can read.
   */
  private static Map<UUID, ContextMemory> readable(Map<UUID, ContextMemory> disputed, String user) {
    boolean isAdmin = SubjectContext.getSubjectContext(user).isAdmin();
    if (hidesOneToSupersede(
        disputed.values(),
        memory -> ContextMemoryVisibility.isVisibleToUser(memory, user, isAdmin))) {
      throw new AuthorizationException(String.format(MAY_NOT_READ_DISPUTED, user));
    }
    return disputed;
  }

  /** Every memory the approval would supersede, a stage-less one included, must be readable. */
  static boolean hidesOneToSupersede(
      Collection<ContextMemory> disputed, Predicate<ContextMemory> isReadable) {
    return disputed.stream()
        .anyMatch(memory -> MemoryConflictDecision.isApproved(memory) && !isReadable.test(memory));
  }

  /**
   * A memory in review holds its disputes; leaving Draft releases them, so a decision retried after
   * its writes landed reads the disputes the task recorded.
   */
  private static List<MemoryDispute> disputesOf(Task task, ContextMemory reviewed) {
    return reviewed.getEntityStatus() == ContextMemoryStatus.DRAFT
        ? listOrEmpty(reviewed.getDisputes())
        : recordedDisputes(task);
  }

  static List<MemoryDispute> recordedDisputes(Task task) {
    MemoryConflictReviewPayload recorded =
        task.getPayload() == null
            ? null
            : JsonUtils.convertValueLenient(task.getPayload(), MemoryConflictReviewPayload.class);
    return recorded == null
        ? List.of()
        : listOrEmpty(recorded.getDisputes()).stream()
            .map(
                disputed ->
                    new MemoryDispute()
                        .withMemory(disputed.getMemory())
                        .withDetectedAt(disputed.getDetectedAt()))
            .toList();
  }

  private static ContextMemory reviewedMemory(Task task) {
    EntityReference about = task.getAbout();
    if (about == null || !Entity.CONTEXT_MEMORY.equals(about.getType())) {
      throw new BadRequestException(NOT_A_MEMORY);
    }
    return Entity.getEntity(
        Entity.CONTEXT_MEMORY, about.getId(), DISPUTED_FIELDS, Include.NON_DELETED);
  }

  /** Archived and deleted ones included; a permanently deleted one is gone, and is skipped. */
  private static Map<UUID, ContextMemory> storedDisputed(List<MemoryDispute> disputes) {
    Map<UUID, ContextMemory> disputed = new HashMap<>();
    disputes.forEach(
        dispute -> {
          UUID id = dispute.getMemory().getId();
          try {
            disputed.put(
                id, Entity.getEntity(Entity.CONTEXT_MEMORY, id, DISPUTED_FIELDS, Include.ALL));
          } catch (EntityNotFoundException deleted) {
            LOG.debug("[MemoryConflictReview] disputed memory {} is gone", id, deleted);
          }
        });
    return disputed;
  }

  /**
   * Without the memories deleted for good. A restore brings back only a memory its document's
   * archive took, so one a person deleted, which carries no archive mark, is gone too.
   */
  static Map<UUID, ContextMemory> stillDisputed(
      Map<UUID, ContextMemory> disputed, Predicate<UUID> archivedWithSources) {
    Map<UUID, ContextMemory> kept = new HashMap<>(disputed);
    kept.values()
        .removeIf(
            memory ->
                Boolean.TRUE.equals(memory.getDeleted())
                    && !archivedWithSources.test(memory.getId()));
    return kept;
  }

  private static ArchivedWithSources archivedWithSources() {
    return new ArchivedWithSources(memoryRepository().getDaoCollection().entityExtensionDAO());
  }

  /** The same check a direct PATCH superseding that memory would face. */
  private static void requireMaySupersede(MemoryChange change, String user) {
    UUID memoryId = change.before().getId();
    DefaultAuthorizer.authorizeUser(
        user,
        new OperationContext(Entity.CONTEXT_MEMORY, GuardedMemoryPatch.diff(change)),
        new ResourceContext<>(
            Entity.CONTEXT_MEMORY, memoryId, null, ResourceContextInterface.Operation.PATCH));
  }

  private static void write(MemoryChange change, String user) {
    GuardedMemoryPatch.apply(
        change,
        new GuardedMemoryPatch.Writer(
            user, ChangeSource.MANUAL, GOVERNANCE_BOT, CHANGED_WHILE_DECIDING));
  }

  private static ContextMemoryRepository memoryRepository() {
    return (ContextMemoryRepository) Entity.getEntityRepository(Entity.CONTEXT_MEMORY);
  }
}
