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

package org.openmetadata.service.events.lifecycle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.events.lifecycle.OrderedLaneExecutor.OrderedTask;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Dispatcher for entity lifecycle events.
 * Manages a collection of EntityLifecycleEventHandler implementations and dispatches
 * events to them based on their configuration and priorities.
 */
@Slf4j
public class EntityLifecycleEventDispatcher {

  private static volatile EntityLifecycleEventDispatcher instance;

  /**
   * Immutable, priority-sorted snapshot replaced wholesale by the synchronized mutators below.
   * Dispatch reads it unsynchronized on the request thread, so it must never be mutated in place:
   * {@code ArrayList#removeIf} shrinks {@code size} and then nulls the vacated tail slot, which a
   * concurrent dispatch — whose stream fence is already bound to the pre-removal size — reads back
   * as a null handler and NPEs on. Registration is not startup-only (a {@code SearchRepository}
   * rebuild and vector-service (re)init both re-register handlers while requests are in flight),
   * so that race is reachable in production, not just under parallel CI.
   */
  private volatile List<EntityLifecycleEventHandler> handlers = List.of();

  private final OrderedLaneExecutor orderedLaneExecutor;

  private EntityLifecycleEventDispatcher() {
    this.orderedLaneExecutor = new OrderedLaneExecutor(this::enqueueLaneFailureRetry);
  }

  public static EntityLifecycleEventDispatcher getInstance() {
    if (instance == null) {
      synchronized (EntityLifecycleEventDispatcher.class) {
        if (instance == null) {
          instance = new EntityLifecycleEventDispatcher();
        }
      }
    }
    return instance;
  }

  /**
   * Register a new lifecycle event handler.
   * Handlers are automatically sorted by priority after registration.
   */
  public synchronized void registerHandler(EntityLifecycleEventHandler handler) {
    if (handler == null) {
      LOG.warn("Attempted to register null entity lifecycle handler");
      return;
    }

    // Check if handler with same name already exists
    boolean exists =
        handlers.stream().anyMatch(h -> h.getHandlerName().equals(handler.getHandlerName()));

    if (exists) {
      LOG.warn("Handler with name '{}' already registered, skipping", handler.getHandlerName());
      return;
    }

    // Build the next snapshot off to the side and publish it in one write, so a
    // concurrent dispatch sees either the old list or the new sorted one, never
    // an intermediate append or a partially sorted array.
    List<EntityLifecycleEventHandler> updated = new ArrayList<>(handlers);
    updated.add(handler);
    publishSorted(updated);

    LOG.info(
        "Registered entity lifecycle handler: {} with priority {}",
        handler.getHandlerName(),
        handler.getPriority());
  }

  /**
   * Swap a handler in under its own name as a single snapshot publish. A {@code SearchRepository}
   * rebuild and a vector-service re-init both need the fresh instance to take over from the stale
   * one; expressing that as unregister-then-register leaves a window with no handler of that name
   * registered, so an entity write landing in it is silently never indexed.
   */
  public synchronized void replaceHandler(EntityLifecycleEventHandler handler) {
    if (handler == null) {
      LOG.warn("Attempted to replace an entity lifecycle handler with null");
      return;
    }

    List<EntityLifecycleEventHandler> updated = new ArrayList<>(handlers);
    boolean replaced = updated.removeIf(h -> h.getHandlerName().equals(handler.getHandlerName()));
    updated.add(handler);
    publishSorted(updated);

    LOG.info(
        "{} entity lifecycle handler: {} with priority {}",
        replaced ? "Replaced" : "Registered",
        handler.getHandlerName(),
        handler.getPriority());
  }

  /**
   * Publish add/remove plus the priority sort as one snapshot, so a concurrent dispatch never walks
   * a list that is momentarily out of priority order.
   */
  private void publishSorted(List<EntityLifecycleEventHandler> updated) {
    updated.sort(Comparator.comparingInt(EntityLifecycleEventHandler::getPriority));
    handlers = List.copyOf(updated);
  }

  /**
   * Unregister a lifecycle event handler by name.
   */
  public synchronized boolean unregisterHandler(String handlerName) {
    List<EntityLifecycleEventHandler> updated = new ArrayList<>(handlers);
    boolean removed = updated.removeIf(h -> h.getHandlerName().equals(handlerName));
    if (removed) {
      publishSorted(updated);
      LOG.info("Unregistered entity lifecycle handler: {}", handlerName);
    }
    return removed;
  }

  /** Drop every registered handler. Visible for testing. */
  synchronized void clearHandlers() {
    handlers = List.of();
  }

  /**
   * Get list of all registered handlers.
   *
   * @return Unmodifiable list of handlers
   */
  public List<EntityLifecycleEventHandler> getHandlers() {
    return handlers;
  }

  /**
   * Dispatch entity created event to all applicable handlers.
   */
  public void onEntityCreated(EntityInterface<?> entity, SubjectContext subjectContext) {
    if (entity == null) return;

    String entityType = entity.getEntityReference().getType();
    LOG.debug("Dispatching entity created event for {} {}", entityType, entity.getId());

    Supplier<EntityInterface<?>> snapshot =
        new LazyEntitySnapshot(entity, EventType.ENTITY_CREATED);
    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      executeHandler(
          entity,
          snapshot,
          EventType.ENTITY_CREATED,
          null,
          e -> handler.onEntityCreated(e, subjectContext),
          handler);
    }
  }

  /**
   * Dispatch bulk entity created event to all applicable handlers.
   *
   * <p>{@code createEntitiesIndex} writes each member's OWN search document, so each member's index
   * work must serialize on its OWN entity-id lane — never the first entity's lane. Submitting the
   * whole batch onto the first id's lane would let a later single update to a non-first member B
   * (which dispatches on B's lane) race B's create-index (on the first id's lane) across two lanes,
   * clobbering B's doc with stale create-time state. So an async handler is dispatched per entity,
   * each keyed on its own id; a sync handler still receives the whole list once for efficiency.
   */
  public void onEntitiesCreated(List<EntityInterface<?>> entities, SubjectContext subjectContext) {
    if (entities == null || entities.isEmpty()) return;

    String entityType = entities.getFirst().getEntityReference().getType();
    LOG.debug(
        "Dispatching bulk entity created event for {} {} entities", entityType, entities.size());

    Map<UUID, Supplier<EntityInterface<?>>> snapshots =
        buildSnapshots(entities, EventType.ENTITY_CREATED);
    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      dispatchBulkCreate(handler, entities, snapshots, subjectContext);
    }
  }

  /**
   * Slice an async bulk create one lane task per entity id (each member's create-index lands on its
   * own single-consumer lane in submission order) so a later single update to a non-first member can
   * never reorder ahead of that member's create-index across lanes. A sync handler runs the whole
   * batch once.
   */
  private void dispatchBulkCreate(
      EntityLifecycleEventHandler handler,
      List<EntityInterface<?>> entities,
      Map<UUID, Supplier<EntityInterface<?>>> snapshots,
      SubjectContext subjectContext) {
    if (handler.isAsync()) {
      for (EntityInterface<?> entity : entities) {
        executeHandler(
            entity,
            snapshots.get(entity.getId()),
            EventType.ENTITY_CREATED,
            null,
            e -> handler.onEntityCreated(e, subjectContext),
            handler);
      }
    } else if (shouldProcess(handler, EventType.ENTITY_CREATED, null)) {
      PostCommitActionQueue.runOrDefer(
          () -> runInline(() -> handler.onEntitiesCreated(entities, subjectContext), handler));
    }
  }

  /**
   * Dispatch entity updated event to all applicable handlers.
   */
  public void onEntityUpdated(
      EntityInterface<?> entity,
      ChangeDescription changeDescription,
      SubjectContext subjectContext) {
    if (entity == null) return;

    String entityType = entity.getEntityReference().getType();
    LOG.debug("Dispatching entity updated event for {} {}", entityType, entity.getId());

    Supplier<EntityInterface<?>> snapshot =
        new LazyEntitySnapshot(entity, EventType.ENTITY_UPDATED);
    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      executeHandler(
          entity,
          snapshot,
          EventType.ENTITY_UPDATED,
          changeDescription,
          e -> handler.onEntityUpdated(e, changeDescription, subjectContext),
          handler);
    }
  }

  /**
   * Dispatch a bulk entity updated event to all applicable handlers.
   * Handlers can implement onEntitiesUpdated for optimized bulk handling. Fallback to
   * per-entity onEntityUpdated if the handler does not override onEntitiesUpdated.
   * Assumes all the entity are of the same type for efficient dispatching (i.e. no loop for validation)
   *
   */
  public void onEntitiesUpdated(
      List<? extends EntityInterface<?>> entities,
      ChangeDescription changeDescription,
      SubjectContext subjectContext) {
    onEntitiesUpdated(entities, changeDescription, subjectContext, EntityUpdateContext.empty());
  }

  public void onEntitiesUpdated(
      List<? extends EntityInterface<?>> entities,
      ChangeDescription changeDescription,
      SubjectContext subjectContext,
      EntityUpdateContext updateContext) {
    if (entities == null || entities.isEmpty()) {
      return;
    }

    String entityType = entities.getFirst().getEntityReference().getType();
    LOG.debug(
        "Dispatching bulk entity updated event for {} ({} entities)", entityType, entities.size());
    Map<UUID, Supplier<EntityInterface<?>>> snapshots =
        buildSnapshots(entities, EventType.ENTITY_UPDATED);
    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      dispatchBulkUpdate(
          handler,
          entities,
          snapshots,
          changeDescription,
          subjectContext,
          updateContext == null ? EntityUpdateContext.empty() : updateContext);
    }
  }

  /**
   * Same-document update races matter for the update path, so a bulk update is sliced one lane task
   * per distinct entity id (each entity's doc rebuild lands on its own lane in submission order)
   * rather than submitting the whole batch onto one arbitrary lane. A sync handler still runs the
   * whole batch once for efficiency.
   */
  private void dispatchBulkUpdate(
      EntityLifecycleEventHandler handler,
      List<? extends EntityInterface<?>> entities,
      Map<UUID, Supplier<EntityInterface<?>>> snapshots,
      ChangeDescription changeDescription,
      SubjectContext subjectContext,
      EntityUpdateContext updateContext) {
    if (handler.isAsync()) {
      for (EntityInterface<?> entity : entities) {
        ChangeDescription change =
            entity.getChangeDescription() != null
                ? entity.getChangeDescription()
                : changeDescription;
        executeHandler(
            entity,
            snapshots.get(entity.getId()),
            EventType.ENTITY_UPDATED,
            change,
            e ->
                handler.onEntityUpdated(
                    e, change, subjectContext, updateContext.forEntity(entity.getId())),
            handler);
      }
    } else if (shouldProcess(handler, EventType.ENTITY_UPDATED, changeDescription)) {
      PostCommitActionQueue.runOrDefer(
          () ->
              runInline(
                  () ->
                      handler.onEntitiesUpdated(
                          entities, changeDescription, subjectContext, updateContext),
                  handler));
    }
  }

  /**
   * Dispatch entity updated event to all applicable handlers.
   */
  public void onEntityUpdated(EntityReference entityReference, SubjectContext subjectContext) {
    if (entityReference == null) return;

    String entityType = entityReference.getType();
    LOG.debug("Dispatching entity updated event for {} {}", entityType, entityReference.getId());

    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      if (!shouldProcess(handler, EventType.ENTITY_UPDATED, null)) {
        continue;
      }
      executeHandler(
          entityReference,
          EventType.ENTITY_UPDATED,
          () -> handler.onEntityUpdated(entityReference, subjectContext),
          handler);
    }
  }

  /**
   * Dispatch entity deleted event to all applicable handlers.
   */
  public void onEntityDeleted(EntityInterface<?> entity, SubjectContext subjectContext) {
    if (entity == null) return;

    String entityType = entity.getEntityReference().getType();
    LOG.debug("Dispatching entity deleted event for {} {}", entityType, entity.getId());

    Supplier<EntityInterface<?>> snapshot =
        new LazyEntitySnapshot(entity, EventType.ENTITY_DELETED);
    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      executeHandler(
          entity,
          snapshot,
          EventType.ENTITY_DELETED,
          null,
          e -> handler.onEntityDeleted(e, subjectContext),
          handler);
    }
  }

  /**
   * Dispatch entity soft deleted or restored event to all applicable handlers.
   */
  public void onEntitySoftDeletedOrRestored(
      EntityInterface<?> entity, boolean isDeleted, SubjectContext subjectContext) {
    if (entity == null) return;

    String entityType = entity.getEntityReference().getType();
    LOG.debug(
        "Dispatching entity soft delete/restore event for {} {} (deleted: {})",
        entityType,
        entity.getId(),
        isDeleted);

    EventType eventType = isDeleted ? EventType.ENTITY_SOFT_DELETED : EventType.ENTITY_RESTORED;
    Supplier<EntityInterface<?>> snapshot = new LazyEntitySnapshot(entity, eventType);
    for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
      executeHandler(
          entity,
          snapshot,
          eventType,
          null,
          e -> handler.onEntitySoftDeletedOrRestored(e, isDeleted, subjectContext),
          handler);
    }
  }

  /**
   * Collects every applicable handler's cleanup for {@code entities} while their rows still exist,
   * and returns one action that runs them in handler priority order. Each handler prepares the
   * entities of one type together. The caller runs it once the hard delete has committed. A handler
   * that fails to prepare or to clean up is logged and never fails the delete or another handler.
   */
  public Runnable prepareHardDelete(List<? extends EntityInterface<?>> entities) {
    List<Runnable> cleanups = new ArrayList<>();
    for (List<EntityInterface<?>> sameType : byEntityType(entities)) {
      String entityType = sameType.getFirst().getEntityReference().getType();
      for (EntityLifecycleEventHandler handler : getApplicableHandlers(entityType)) {
        cleanups.add(
            prepareHardDelete(
                handler,
                sameType.size() + " " + entityType,
                () -> handler.prepareHardDelete(sameType)));
      }
    }
    return () -> cleanups.forEach(Runnable::run);
  }

  /** The default of {@link EntityLifecycleEventHandler#prepareHardDelete(List)}. */
  static Runnable prepareEachHardDelete(
      EntityLifecycleEventHandler handler, List<? extends EntityInterface<?>> entities) {
    List<Runnable> cleanups = new ArrayList<>(entities.size());
    for (EntityInterface<?> entity : entities) {
      cleanups.add(
          prepareHardDelete(
              handler, String.valueOf(entity.getId()), () -> handler.prepareHardDelete(entity)));
    }
    return () -> cleanups.forEach(Runnable::run);
  }

  private static List<List<EntityInterface<?>>> byEntityType(
      List<? extends EntityInterface<?>> entities) {
    Map<String, List<EntityInterface<?>>> byType = new LinkedHashMap<>();
    for (EntityInterface<?> entity : entities) {
      byType
          .computeIfAbsent(entity.getEntityReference().getType(), type -> new ArrayList<>())
          .add(entity);
    }
    return List.copyOf(byType.values());
  }

  private static Runnable prepareHardDelete(
      EntityLifecycleEventHandler handler, String deleted, Supplier<Runnable> prepare) {
    Runnable cleanup = () -> {};
    try {
      Runnable prepared = prepare.get();
      if (prepared != null) {
        cleanup = () -> runInline(prepared, handler);
      }
    } catch (RuntimeException e) {
      LOG.error(
          "Entity lifecycle handler '{}' could not prepare the hard delete of {}",
          handler.getHandlerName(),
          deleted,
          e);
    }
    return cleanup;
  }

  /**
   * Runs {@code work} off the calling thread, after every task already queued for each of {@code
   * entities}: once per ordered lane, with the entities that lane serializes. A part that throws,
   * or that a full lane sheds, goes to the search retry queue for each of its entities. The future
   * completes once every part has run, whether or not it threw; it never completes when a part is
   * shed, so a caller that waits on it bounds the wait.
   */
  public CompletableFuture<Void> submitInEntityOrder(
      List<EntityReference> entities, String operation, Consumer<List<EntityReference>> work) {
    Map<UUID, EntityReference> byId = new LinkedHashMap<>();
    entities.forEach(entity -> byId.put(entity.getId(), entity));
    List<CompletableFuture<Void>> parts = new ArrayList<>();
    orderedLaneExecutor.submitPerLane(
        byId.keySet(),
        laneIds -> {
          List<EntityReference> lane = laneIds.stream().map(byId::get).toList();
          CompletableFuture<Void> part = new CompletableFuture<>();
          parts.add(part);
          return new OrderedLaneBatchTask(() -> runPart(work, lane, part), operation, lane);
        });
    return CompletableFuture.allOf(parts.toArray(CompletableFuture[]::new));
  }

  private static void runPart(
      Consumer<List<EntityReference>> work,
      List<EntityReference> lane,
      CompletableFuture<Void> part) {
    try {
      work.accept(lane);
    } finally {
      part.complete(null);
    }
  }

  private List<EntityLifecycleEventHandler> getApplicableHandlers(String entityType) {
    return handlers.stream()
        .filter(
            handler -> {
              var supportedTypes = handler.getSupportedEntityTypes();
              return supportedTypes.isEmpty() || supportedTypes.contains(entityType);
            })
        .toList();
  }

  private void executeHandler(
      EntityInterface<?> entity,
      Supplier<EntityInterface<?>> snapshotSupplier,
      EventType eventType,
      ChangeDescription changeDescription,
      Consumer<EntityInterface<?>> handlerCall,
      EntityLifecycleEventHandler handler) {
    if (!shouldProcess(handler, eventType, changeDescription)) {
      return;
    }
    PostCommitActionQueue.runOrDefer(
        () -> executeHandlerAfterCommit(entity, snapshotSupplier, eventType, handlerCall, handler));
  }

  private void executeHandlerAfterCommit(
      EntityInterface<?> entity,
      Supplier<EntityInterface<?>> snapshotSupplier,
      EventType eventType,
      Consumer<EntityInterface<?>> handlerCall,
      EntityLifecycleEventHandler handler) {
    if (handler.isAsync()) {
      EntityInterface<?> snapshot = snapshotSupplier.get();
      if (snapshot != null) {
        orderedLaneExecutor.submit(
            entity.getId(), laneTask(entity, eventType, () -> handlerCall.accept(snapshot)));
      }
    } else {
      runInline(() -> handlerCall.accept(entity), handler);
    }
  }

  private Map<UUID, Supplier<EntityInterface<?>>> buildSnapshots(
      List<? extends EntityInterface<?>> entities, EventType eventType) {
    Map<UUID, Supplier<EntityInterface<?>>> snapshots = new HashMap<>();
    for (EntityInterface<?> entity : entities) {
      snapshots.computeIfAbsent(entity.getId(), id -> new LazyEntitySnapshot(entity, eventType));
    }
    return snapshots;
  }

  private boolean shouldProcess(
      EntityLifecycleEventHandler handler,
      EventType eventType,
      ChangeDescription changeDescription) {
    try {
      return handler.shouldProcess(eventType, changeDescription);
    } catch (Throwable failure) {
      LOG.error(
          "Entity lifecycle handler '{}' failed while filtering '{}'; processing the event",
          handler.getHandlerName(),
          eventType,
          failure);
      return true;
    }
  }

  /**
   * Snapshot the committed entity off the live request POJO so the async indexer never persists a
   * state the request thread masks or strips after dispatch (REST PII masking, clearFields, secret
   * masking on connections). Dispatch runs post-commit on the request thread, so a serialization
   * failure here must neither 5xx an already-committed write nor silently drop the index update:
   * route the entity locator to the durable search-index retry outbox (the worker rebuilds the doc
   * from committed DB state) and return {@code null} so the caller skips the lane submit. Catches any
   * {@link Throwable} (incl. {@link Error}) to match the lane-level retry net in {@link
   * #enqueueLaneFailureRetry}, so even a pathological serialization error still lands in the outbox
   * instead of escaping to the post-commit request thread.
   */
  private EntityInterface<?> snapshotOrEnqueueRetry(
      EntityInterface<?> entity, EventType eventType) {
    EntityInterface<?> snapshot;
    try {
      snapshot = JsonUtils.deepCopy(entity, entity.getClass());
    } catch (Throwable serializationFailure) {
      LOG.error(
          "Snapshot serialization failed for {} '{}'; routing to durable search-index retry outbox",
          eventType,
          entity.getId(),
          serializationFailure);
      enqueueLaneFailureRetry(laneTask(entity, eventType, () -> {}), serializationFailure);
      snapshot = null;
    }
    return snapshot;
  }

  /**
   * Request-thread-only, one-shot memoized snapshot shared across every async handler for one entity
   * in a single dispatch, so a wide POJO is serialized once rather than once per async handler. The
   * snapshot (or its failure routing) happens at most once on first {@link #get()}.
   */
  private final class LazyEntitySnapshot implements Supplier<EntityInterface<?>> {
    private final EntityInterface<?> entity;
    private final EventType eventType;
    private boolean computed;
    private EntityInterface<?> snapshot;

    private LazyEntitySnapshot(EntityInterface<?> entity, EventType eventType) {
      this.entity = entity;
      this.eventType = eventType;
    }

    @Override
    public EntityInterface<?> get() {
      if (!computed) {
        snapshot = snapshotOrEnqueueRetry(entity, eventType);
        computed = true;
      }
      return snapshot;
    }
  }

  private void executeHandler(
      EntityReference reference,
      EventType eventType,
      Runnable handlerExecution,
      EntityLifecycleEventHandler handler) {
    PostCommitActionQueue.runOrDefer(
        () -> executeHandlerAfterCommit(reference, eventType, handlerExecution, handler));
  }

  private void executeHandlerAfterCommit(
      EntityReference reference,
      EventType eventType,
      Runnable handlerExecution,
      EntityLifecycleEventHandler handler) {
    if (handler.isAsync()) {
      orderedLaneExecutor.submit(
          reference.getId(), laneTask(reference, eventType, handlerExecution));
    } else {
      runInline(handlerExecution, handler);
    }
  }

  /**
   * Wrap the async handler run in an {@link OrderedLaneTask} carrying the entity locator so a {@link
   * Throwable} (including an {@link Error}) escaping the handler's own catch lands the side-effect in
   * the durable, entity-keyed search-index retry outbox via {@link #enqueueLaneFailureRetry} instead
   * of only logging — and so a lane-queue-full shed routes the same locator to the outbox.
   */
  private OrderedLaneTask laneTask(
      EntityInterface<?> entity, EventType eventType, Runnable handlerExecution) {
    EntityReference reference = entity.getEntityReference();
    return new OrderedLaneTask(
        handlerExecution,
        eventType.value(),
        entity.getId() != null ? entity.getId().toString() : null,
        entity.getFullyQualifiedName(),
        reference != null ? reference.getType() : null);
  }

  public void enqueueOntologyEmbedding(EntityReference reference, Runnable refresh) {
    orderedLaneExecutor.submit(
        reference.getId(), laneTask(reference, EventType.ENTITY_UPDATED, refresh));
  }

  private OrderedLaneTask laneTask(
      EntityReference reference, EventType eventType, Runnable handlerExecution) {
    return new OrderedLaneTask(
        handlerExecution,
        eventType.value(),
        reference.getId() != null ? reference.getId().toString() : null,
        reference.getFullyQualifiedName(),
        reference.getType());
  }

  private static void runInline(Runnable handlerExecution, EntityLifecycleEventHandler handler) {
    try {
      handlerExecution.run();
    } catch (Exception e) {
      LOG.error("Sync entity lifecycle handler '{}' failed", handler.getHandlerName(), e);
    }
  }

  /**
   * Net for the durability gaps: a lane task that throws (any {@link Throwable}, incl. {@link Error})
   * before reaching a self-enqueueing {@code SearchRepository} method, or a task shed because its lane
   * queue was full, lands in the entity-keyed search-index retry outbox instead of being lost. Every
   * async handler lane task carries an {@link OrderedLaneTask} locator, so the retry worker reindexes
   * the entity's current committed state.
   */
  private void enqueueLaneFailureRetry(OrderedTask task, Throwable failure) {
    if (task instanceof OrderedLaneTask locatorTask) {
      LOG.warn(
          "Async ordered-lane task '{}' failed or was shed; enqueuing durable retry",
          locatorTask.operation(),
          failure);
      SearchIndexRetryQueue.enqueue(
          locatorTask.entityId(),
          locatorTask.entityFqn(),
          locatorTask.entityType() == null ? "" : locatorTask.entityType(),
          SearchIndexRetryQueue.failureReason(locatorTask.operation(), failure));
    } else if (task instanceof OrderedLaneBatchTask batch) {
      LOG.warn(
          "Async ordered-lane task '{}' for {} entities failed or was shed; enqueuing durable retry",
          batch.operation(),
          batch.entities().size(),
          failure);
      String reason = SearchIndexRetryQueue.failureReason(batch.operation(), failure);
      batch
          .entities()
          .forEach(
              entity ->
                  SearchIndexRetryQueue.enqueue(
                      String.valueOf(entity.getId()),
                      entity.getFullyQualifiedName(),
                      entity.getType() == null ? "" : entity.getType(),
                      reason));
    } else {
      LOG.error("Async entity lifecycle lane task failed with no locator; cannot enqueue", failure);
    }
  }

  /**
   * Shutdown the dispatcher and its ordered-lane executor, draining in-flight async work and
   * flushing anything still queued at hard-stop to the search-index retry outbox so the
   * {@code SearchIndexRetryWorker} recovers it. Should be called during application shutdown.
   */
  public void shutdown() {
    LOG.info("Shutting down EntityLifecycleEventDispatcher");
    orderedLaneExecutor.close();
  }

  /**
   * Get count of registered handlers.
   *
   * @return Number of registered handlers
   */
  public int getHandlerCount() {
    return handlers.size();
  }
}
