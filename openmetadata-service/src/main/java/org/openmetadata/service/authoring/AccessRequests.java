package org.openmetadata.service.authoring;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.ConversationRepository.MAX_MESSAGE_LENGTH;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.feed.CreateConversation;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.WebsocketNotificationHandler;

/**
 * Passes on a request for access from someone who can't open an entity to the people who can grant
 * it, as a conversation that mentions them.
 */
@Slf4j
public class AccessRequests {
  private static final String REQUEST_FIELDS =
      EntityUtil.addField(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS);

  /**
   * Sends the request. The caller is never told that the entity does not exist or has nobody to ask,
   * because that would confirm what they are not allowed to see.
   */
  public void send(String entityType, String fqn, EntityReference asker, String reason) {
    requireNoMention(reason);
    try {
      EntityInterface entity =
          Entity.getEntityByName(entityType, fqn, REQUEST_FIELDS, Include.NON_DELETED);
      List<EntityReference> deciders = findDeciders(entity);
      if (deciders.isEmpty()) {
        LOG.warn("Nobody owns {} {} or its domain, so no one gets a request", entityType, fqn);
      } else {
        ask(entityType, entity, deciders, asker, reason);
      }
    } catch (EntityNotFoundException e) {
      LOG.debug("Access requested to a {} that does not exist", entityType);
    }
  }

  /**
   * Whoever a message mentions gets it with the name of the entity it is about, so the asker could
   * have that sent to anyone. Checked before the entity is looked up, or the refusal would tell.
   */
  private static void requireNoMention(String reason) {
    if (!MessageParser.getEntityLinks(reason).isEmpty()) {
      throw new IllegalArgumentException("The reason can't mention people or link to assets");
    }
  }

  private static List<EntityReference> findDeciders(EntityInterface entity) {
    return nullOrEmpty(entity.getOwners()) ? domainOwners(entity) : entity.getOwners();
  }

  private static List<EntityReference> domainOwners(EntityInterface entity) {
    List<EntityReference> domains = listOrEmpty(entity.getDomains());
    return domains.stream().map(AccessRequests::ownersOf).flatMap(List::stream).distinct().toList();
  }

  private static List<EntityReference> ownersOf(EntityReference domain) {
    EntityInterface found = Entity.getEntity(domain, Entity.FIELD_OWNERS, Include.NON_DELETED);
    return listOrEmpty(found.getOwners());
  }

  private static void ask(
      String entityType,
      EntityInterface entity,
      List<EntityReference> deciders,
      EntityReference asker,
      String reason) {
    CreateConversation request =
        new CreateConversation()
            .withAbout(new EntityLink(entityType, entity.getFullyQualifiedName()).getLinkString())
            .withMessage(mention(deciders, MAX_MESSAGE_LENGTH - reason.length()) + reason);
    WebsocketNotificationHandler.notifyMentioned(
        Entity.getConversationRepository().createUnchecked(asker, request));
  }

  /**
   * Mentions as many as fit. A message refused for its length would lose the request, and would
   * tell the asker that the entity exists.
   */
  static String mention(List<EntityReference> deciders, int room) {
    StringBuilder mentions = new StringBuilder();
    for (EntityReference decider : deciders) {
      String mention =
          new EntityLink(decider.getType(), decider.getFullyQualifiedName()).getLinkString() + " ";
      if (mentions.length() + mention.length() <= room) {
        mentions.append(mention);
      }
    }
    return mentions.toString();
  }
}
