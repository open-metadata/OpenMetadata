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

package org.openmetadata.service.alerting;

import io.micrometer.core.instrument.Metrics;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.events.AlertSchedulingInfo;
import org.openmetadata.schema.api.events.TypedEvent;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.alerting.consumer.AlertConsumerFactories;
import org.openmetadata.service.config.AlertingConfiguration;
import org.openmetadata.service.events.consumer.AlertRows;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.ConsumerStates;
import org.openmetadata.service.events.consumer.bootstrap.ConsumerRuntimeAssembly;
import org.openmetadata.service.events.consumer.ledger.AlertProgress;
import org.openmetadata.service.events.consumer.ledger.AlertRecord;
import org.openmetadata.service.events.consumer.ledger.JdbiAlertStore;
import org.openmetadata.service.util.ChangeEventJsonUtils;

/**
 * What alerting needs on a server besides the consumer runtime that runs the alerts: its settings,
 * the alert API's reads, and the sweep of rows left by deleted alerts.
 */
@Slf4j
public final class AlertingLifecycle {
  private static AlertingLifecycle instance;
  private static volatile boolean initialized = false;
  private final AlertReconciler reconciler;

  private AlertingLifecycle(OpenMetadataApplicationConfig config) {
    AlertingConfiguration alerting = config.getAlertingConfiguration();
    alerting
        .retiredSettingsInUse()
        .forEach(
            setting -> LOG.info("Alerting setting {} is no longer used and is ignored", setting));
    this.reconciler =
        new AlertReconciler(
            new JdbiAlertStore(),
            new ReconcilerMetrics(Metrics.globalRegistry, System::currentTimeMillis));
    this.reconciler.start();
    LOG.info("Alerting started");
  }

  public static AlertingLifecycle getInstance() {
    if (!initialized) {
      throw new IllegalStateException("Alerting is not initialized");
    }
    return instance;
  }

  public static synchronized void initialize(OpenMetadataApplicationConfig config) {
    if (!initialized) {
      instance = new AlertingLifecycle(config);
      initialized = true;
    } else {
      LOG.info("Alerting is already initialized");
    }
  }

  /**
   * How one alert stands right now, so "why is it not firing" is one request: whether it is
   * enabled, how far it has read, and when and where its last turn ended.
   */
  public AlertSchedulingInfo getSchedulingInfo(UUID alertId) {
    EventSubscription alert = AlertRows.read(alertId);
    AlertProgress progress =
        AlertProgress.of(alert, AlertConsumerFactories.readsChangeEvents(alert));
    Optional<ConsumerStates.LastTurn> lastTurn =
        ConsumerRuntimeAssembly.states(Entity.getJdbi())
            .lastTurn(new ConsumerKey(alertId.toString()));
    return new AlertSchedulingInfo()
        .withEnabled(!Boolean.FALSE.equals(alert.getEnabled()))
        .withCurrentOffset(progress.currentOffset())
        .withLatestOffset(progress.latestOffset())
        .withLag(progress.unread())
        .withLastTurnEndedAt(lastTurn.map(turn -> turn.endedAt().toEpochMilli()).orElse(null))
        .withLastTurnBy(lastTurn.map(ConsumerStates.LastTurn::server).orElse(null));
  }

  /** One reconcile round now, on the calling thread. Unlike a periodic round, a failure throws. */
  public ReconcileRound reconcileNow() {
    return reconciler.reconcile();
  }

  public boolean checkIfPublisherPublishedAllEvents(UUID subscriptionID) {
    EventSubscription alert = AlertRows.read(subscriptionID);
    return AlertProgress.of(alert, AlertConsumerFactories.readsChangeEvents(alert)).caughtUp();
  }

  public List<FailedEventResponse> getFailedEventsByIdAndSource(
      UUID subscriptionId, String source, int limit, int paginationOffset) {
    if (CommonUtil.nullOrEmpty(source)) {
      return Entity.getCollectionDAO()
          .changeEventDAO()
          .listFailedEventsById(subscriptionId.toString(), limit, paginationOffset);
    } else {
      return Entity.getCollectionDAO()
          .changeEventDAO()
          .listFailedEventsByIdAndSource(
              subscriptionId.toString(), source, limit, paginationOffset);
    }
  }

  public List<TypedEvent> listEventsForSubscription(UUID subscriptionId, int limit, long offset) {
    Optional<EventSubscriptionOffset> eventSubscriptionOffset =
        getEventSubscriptionOffset(subscriptionId);
    if (eventSubscriptionOffset.isEmpty()) {
      return Collections.emptyList();
    }

    return Entity.getCollectionDAO()
        .changeEventDAO()
        .listAllEventsWithStatuses(subscriptionId.toString(), limit, offset);
  }

  public List<FailedEventResponse> getFailedEventsById(UUID subscriptionId, int limit, int offset) {
    return Entity.getCollectionDAO()
        .changeEventDAO()
        .listFailedEventsById(subscriptionId.toString(), limit, offset);
  }

  public List<FailedEventResponse> getAllFailedEvents(
      String source, int limit, int paginationOffset) {
    if (CommonUtil.nullOrEmpty(source)) {
      return Entity.getCollectionDAO()
          .changeEventDAO()
          .listAllFailedEvents(limit, paginationOffset);
    } else {
      return Entity.getCollectionDAO()
          .changeEventDAO()
          .listAllFailedEventsBySource(source, limit, paginationOffset);
    }
  }

  public List<ChangeEvent> getSuccessfullySentChangeEventsForAlert(
      UUID id, int limit, int paginationOffset) {
    Optional<EventSubscriptionOffset> eventSubscriptionOffset = getEventSubscriptionOffset(id);
    if (eventSubscriptionOffset.isEmpty()) {
      return Collections.emptyList();
    }

    List<String> successfullySentChangeEvents =
        Entity.getCollectionDAO()
            .eventSubscriptionDAO()
            .getSuccessfulChangeEventBySubscriptionId(id.toString(), limit, paginationOffset);

    return successfullySentChangeEvents.stream()
        .map(e -> ChangeEventJsonUtils.readOrNull(e, ChangeEvent.class))
        .filter(Objects::nonNull)
        .collect(Collectors.toList());
  }

  // Reading never creates the row: an alert that has never run reports the latest offset as both
  // its position and its start, and where it really starts is decided when its first turn runs.
  public Optional<EventSubscriptionOffset> getEventSubscriptionOffset(UUID subscriptionID) {
    return Optional.of(AlertRecord.positionOrLatest(subscriptionID));
  }

  public int countTotalEvents(UUID id, TypedEvent.Status status) {
    return switch (status) {
      case FAILED -> Entity.getCollectionDAO()
          .eventSubscriptionDAO()
          .countFailedEventsById(id.toString());
      case SUCCESSFUL -> Entity.getCollectionDAO()
          .eventSubscriptionDAO()
          .countSuccessfulEventsBySubscriptionId(id.toString());
      default -> throw new IllegalArgumentException("Unknown event status: " + status);
    };
  }

  public int countTotalEvents(UUID id) {
    return Entity.getCollectionDAO()
        .eventSubscriptionDAO()
        .countAllEventsWithStatuses(id.toString());
  }

  public boolean doesRecordExist(UUID id) {
    return Entity.getCollectionDAO().changeEventDAO().recordExists(id.toString()) > 0;
  }

  public static void shutDown() {
    LOG.info("Shutting down alerting");
    if (instance != null) {
      instance.reconciler.stop();
    }
  }
}
