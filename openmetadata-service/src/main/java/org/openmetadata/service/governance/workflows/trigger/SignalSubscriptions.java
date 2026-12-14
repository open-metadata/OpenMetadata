package org.openmetadata.service.governance.workflows.trigger;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.eventsubscription.api.EventSubscription;

/**
 * The start subscriptions of each signal, with the trigger process each belongs to, cached so a
 * start does not query Flowable's subscriptions. A start that finds its cached subscription's
 * version gone, after a redeploy, forgets the signal and reads it again; a change to the workflow
 * definitions clears the cache.
 */
public final class SignalSubscriptions {
  /** A start event subscribed to a signal. */
  public record StartSubscription(
      EventSubscription subscription, String processDefinitionId, String triggerProcessKey) {}

  private final RuntimeService runtime;
  private final RepositoryService repository;
  private final Map<String, List<StartSubscription>> bySignal = new ConcurrentHashMap<>();
  private volatile String epoch = "";

  public SignalSubscriptions(RuntimeService runtime, RepositoryService repository) {
    this.runtime = runtime;
    this.repository = repository;
  }

  /** The start subscriptions of the signal that belong to {@code triggerProcessKey}. */
  public List<StartSubscription> of(String signal, String triggerProcessKey) {
    return bySignal.computeIfAbsent(signal, this::read).stream()
        .filter(start -> start.triggerProcessKey().equals(triggerProcessKey))
        .toList();
  }

  /**
   * Keeps the cache only while the workflow definitions are at {@code current}: a deploy, redeploy,
   * suspend or resume moves the epoch, and the subscriptions are read again.
   */
  public synchronized void atEpoch(String current) {
    if (!current.equals(epoch)) {
      bySignal.clear();
      epoch = current;
    }
  }

  public void forget(String signal) {
    bySignal.remove(signal);
  }

  public void clear() {
    bySignal.clear();
  }

  private List<StartSubscription> read(String signal) {
    return runtime
        .createEventSubscriptionQuery()
        .eventType("signal")
        .eventName(signal)
        .list()
        .stream()
        .filter(subscription -> subscription.getExecutionId() == null)
        .map(this::withKey)
        .filter(Objects::nonNull)
        .toList();
  }

  private StartSubscription withKey(EventSubscription subscription) {
    ProcessDefinition definition =
        repository
            .createProcessDefinitionQuery()
            .processDefinitionId(subscription.getProcessDefinitionId())
            .singleResult();
    return definition == null
        ? null
        : new StartSubscription(subscription, definition.getId(), definition.getKey());
  }
}
