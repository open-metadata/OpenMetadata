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

package org.openmetadata.service.events;

import static org.openmetadata.service.events.ChangeEvents.createChangeEventForEntity;
import static org.openmetadata.service.events.ChangeEvents.getChangeEventFromResponseContext;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.util.WebsocketNotificationHandler;

@Slf4j
public class ChangeEventHandler implements EventHandler {
  private final WebsocketNotificationHandler websocketNotificationHandler =
      new WebsocketNotificationHandler();

  public void init(OpenMetadataApplicationConfig config) {}

  public Void process(
      ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
    if (!"GET".equals(requestContext.getMethod()) && responseContext.getEntity() != null) {
      websocketNotificationHandler.processNotifications(responseContext);
      recordChangeEvent(requestContext, responseContext);
    }
    return null;
  }

  private static void recordChangeEvent(
      ContainerRequestContext requestContext, ContainerResponseContext responseContext) {
    final String loggedInUserName =
        requestContext.getSecurityContext().getUserPrincipal().getName();
    final String impersonatingBot =
        SecurityUtil.getImpersonatingBot(requestContext.getSecurityContext());
    try {
      getChangeEventFromResponseContext(responseContext, loggedInUserName)
          .filter(event -> !event.getEventType().equals(EventType.ENTITY_NO_CHANGE))
          .filter(event -> !event.getEntityType().equals(Entity.QUERY))
          // Test connection workflows do not produce change events.
          .filter(event -> !event.getEntityType().equals(Entity.WORKFLOW))
          .ifPresent(event -> insertChangeEvent(event, loggedInUserName, impersonatingBot));
    } catch (Exception e) {
      LOG.error(
          "Failed to capture the change event for method {} due to ",
          requestContext.getMethod(),
          e);
    }
  }

  private static void insertChangeEvent(
      ChangeEvent changeEvent, String loggedInUserName, String impersonatingBot) {
    // The event names the request that made the change. The entity can name an earlier
    // writer: an edit undone in its session keeps the version it returns to.
    changeEvent.setUserName(loggedInUserName);
    changeEvent.setImpersonatedBy(impersonatingBot);
    LOG.debug(
        "Recording change event {}:{}:{}:{}",
        changeEvent.getTimestamp(),
        changeEvent.getEntityId(),
        changeEvent.getEventType(),
        changeEvent.getEntityType());
    if (changeEvent.getEntity() != null) {
      changeEvent = withMaskedEntity(changeEvent);
    }

    // Audit log is written asynchronously by AuditLogConsumer from the change_event table
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
  }

  /**
   * The change event a REST write of {@code entity} records, for a write made outside a request:
   * the event this filter builds from the response, with the entity masked. Like that event, it
   * names {@code userName} and the bot of the request making the write, not the entity's writers.
   */
  public static ChangeEvent entityChangeEvent(
      String userName, EventType eventType, EntityInterface<?> entity) {
    ChangeEvent changeEvent =
        createChangeEventForEntity(userName, eventType, entity)
            .withImpersonatedBy(ImpersonationContext.getImpersonatedBy());
    return withMaskedEntity(changeEvent);
  }

  private static ChangeEvent withMaskedEntity(ChangeEvent changeEvent) {
    ChangeEvent stored = copyChangeEvent(changeEvent);
    stored.setEntity(JsonUtils.pojoToMaskedJson(changeEvent.getEntity()));
    return stored;
  }

  public static ChangeEvent copyChangeEvent(ChangeEvent changeEvent) {
    return new ChangeEvent()
        .withId(changeEvent.getId())
        .withEventType(changeEvent.getEventType())
        .withEntityId(changeEvent.getEntityId())
        .withEntityType(changeEvent.getEntityType())
        .withEntityFullyQualifiedName(changeEvent.getEntityFullyQualifiedName())
        .withDomains(changeEvent.getDomains())
        .withRecursive(changeEvent.getRecursive())
        .withUserName(changeEvent.getUserName())
        .withImpersonatedBy(changeEvent.getImpersonatedBy())
        .withTimestamp(changeEvent.getTimestamp())
        .withChangeDescription(changeEvent.getChangeDescription())
        .withIncrementalChangeDescription(changeEvent.getIncrementalChangeDescription())
        .withCurrentVersion(changeEvent.getCurrentVersion())
        .withPreviousVersion(changeEvent.getPreviousVersion());
  }

  public void close() {
    /* Nothing to do */
  }
}
