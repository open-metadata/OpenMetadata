/*
 *  Copyright 2024 Collate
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
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.ANNOUNCEMENT;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.feed.Announcement;
import org.openmetadata.schema.type.AnnouncementStatus;
import org.openmetadata.schema.type.AnnouncementType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
@Repository
public class AnnouncementRepository extends EntityRepository<Announcement> {

  public static final String COLLECTION_PATH = "/v1/announcements";

  /** Mirrors {@code maxLength} on {@code customTypeName} in announcement.json. */
  private static final int MAX_CUSTOM_TYPE_NAME_LENGTH = 64;

  public AnnouncementRepository() {
    super(
        COLLECTION_PATH,
        ANNOUNCEMENT,
        Announcement.class,
        Entity.getCollectionDAO().announcementDAO(),
        "",
        "");
    supportsSearch = false;
    quoteFqn = false;
  }

  public AnnouncementRepository(Jdbi jdbi) {
    super(
        COLLECTION_PATH, ANNOUNCEMENT, Announcement.class, initializeAnnouncementDao(jdbi), "", "");
    supportsSearch = false;
    quoteFqn = false;
  }

  @Override
  public void setFullyQualifiedName(Announcement announcement) {
    announcement.setFullyQualifiedName(FullyQualifiedName.quoteName(announcement.getName()));
  }

  @Override
  public void prepare(Announcement announcement, boolean update) {
    if (announcement.getName() == null) {
      announcement.setName("announcement-" + announcement.getId());
    }
    inheritOwnersAndDomainsFromTargetEntity(announcement);
    // Backfill the default so a type is guaranteed even when the POJO initializer is bypassed
    // (e.g. an explicit "type": null on create, or a JSON Patch that removes /type).
    if (announcement.getType() == null) {
      announcement.setType(AnnouncementType.Notice);
    }
    validateTypeFields(announcement);
    validateTimeWindow(announcement);
    announcement.setStatus(deriveStatus(announcement));
  }

  /**
   * The schema requires both times, but bean validation only runs on the create/PUT body. PATCH
   * binds the patched JSON straight to the POJO, so a remove op would otherwise store an
   * announcement with no window.
   */
  private void validateTimeWindow(Announcement announcement) {
    if (announcement.getStartTime() == null || announcement.getEndTime() == null) {
      throw new IllegalArgumentException("startTime and endTime are required for an announcement");
    }
  }

  /**
   * Status is a function of the time window and is never persisted: nothing rewrites a stored
   * value when the window opens or closes, so it is derived on every read instead. A row written
   * before PATCH enforced the window may lack a time; it gets no status rather than failing the
   * whole list.
   */
  private AnnouncementStatus deriveStatus(Announcement announcement) {
    Long startTime = announcement.getStartTime();
    Long endTime = announcement.getEndTime();
    AnnouncementStatus status = null;
    if (startTime != null && endTime != null) {
      long now = System.currentTimeMillis();
      if (endTime < now) {
        status = AnnouncementStatus.Expired;
      } else if (startTime > now) {
        status = AnnouncementStatus.Scheduled;
      } else {
        status = AnnouncementStatus.Active;
      }
    }
    return status;
  }

  /**
   * `color` and `customTypeName` only mean anything on a {@code Custom} announcement. The form
   * enforces that, but API, MCP and script callers do not go through the form, so without this the
   * server would store a colour the UI never reads, or a Custom announcement with no label and no
   * colour that falls back to the UI's pink default — a colour its author never chose.
   */
  private void validateTypeFields(Announcement announcement) {
    if (announcement.getType() != AnnouncementType.Custom) {
      announcement.setColor(null);
      announcement.setCustomTypeName(null);
      return;
    }

    if (announcement.getColor() == null) {
      throw new IllegalArgumentException("color is required when the announcement type is Custom");
    }
    announcement.setCustomTypeName(validCustomTypeName(announcement.getCustomTypeName()));
  }

  /**
   * The schema's {@code minLength}/{@code maxLength} only run on {@code @Valid CreateAnnouncement},
   * so they cover create and PUT alone — PATCH binds the patched JSON straight to the POJO with no
   * bean validation, and a 200-character name sent that way was stored as it arrived. Checking here
   * covers all three paths at once.
   *
   * <p>Length is measured after trimming, which is the value actually stored; the schema measures
   * the value as sent. A name that is only over the limit because of surrounding whitespace is
   * therefore accepted here and rejected by the schema on create — the stricter of the two wins,
   * and neither can store an over-length name.
   */
  private String validCustomTypeName(String customTypeName) {
    String trimmed = nullOrEmpty(customTypeName) ? "" : customTypeName.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(
          "customTypeName is required when the announcement type is Custom");
    }
    if (trimmed.length() > MAX_CUSTOM_TYPE_NAME_LENGTH) {
      throw new IllegalArgumentException(
          "customTypeName cannot be longer than " + MAX_CUSTOM_TYPE_NAME_LENGTH + " characters");
    }
    return trimmed;
  }

  @Override
  public void storeEntity(Announcement announcement, boolean update) {
    List<EntityReference> owners = announcement.getOwners();
    List<EntityReference> domains = announcement.getDomains();
    AnnouncementStatus status = announcement.getStatus();
    announcement.withOwners(null).withDomains(null).withStatus(null);

    if (update) {
      store(announcement, true);
    } else {
      ((CollectionDAO.AnnouncementDAO) dao)
          .insertAnnouncement(
              announcement.getId().toString(),
              JsonUtils.pojoToJson(announcement),
              announcement.getFullyQualifiedName());
    }

    announcement.withOwners(owners).withDomains(domains).withStatus(status);
  }

  @Override
  public void setFields(Announcement announcement, Fields fields, RelationIncludes includes) {
    announcement.setStatus(deriveStatus(announcement));
    announcement.setOwners(
        fields.contains(FIELD_OWNERS) ? getOwners(announcement) : announcement.getOwners());
    announcement.setDomains(
        fields.contains(FIELD_DOMAINS) ? getDomains(announcement) : announcement.getDomains());
  }

  /**
   * The list path never reaches {@link #setFields}: {@code setFieldsInBulk} goes straight to the
   * registered field fetchers. Deriving status only there left a row reporting {@code Expired} on a
   * GET by id and the stored write-time snapshot in the list that the status filter had already
   * matched it into — so the filter and the payload disagreed for exactly the rows the filter
   * exists to find.
   */
  @Override
  public void setFieldsInBulk(Fields fields, List<Announcement> entities) {
    if (!nullOrEmpty(entities)) {
      entities.forEach(announcement -> announcement.setStatus(deriveStatus(announcement)));
    }
    super.setFieldsInBulk(fields, entities);
  }

  /**
   * An announcement about an asset is posted on that asset, so its create is decided against the
   * asset's stored owners and domains, as every create is against its stored container
   * (ADR:2026-11-03-a-create-is-authorized-against-its-stored-container). Without a parent the
   * create context has no owners, and isOwner() refuses the asset's own owners.
   */
  @Override
  public EntityInterface<?> getParentEntity(final Announcement announcement, final String fields) {
    return nullOrEmpty(announcement.getEntityLink())
        ? null
        : getAnnouncedAsset(MessageParser.EntityLink.parse(announcement.getEntityLink()), fields);
  }

  /** A domain has owners but no domains, so the asset is read with only the fields it supports. */
  private static EntityInterface<?> getAnnouncedAsset(
      final MessageParser.EntityLink entityLink, final String fields) {
    final EntityRepository<?> assetRepository =
        Entity.getEntityRepository(entityLink.getEntityType());
    return assetRepository.getByName(
        null, entityLink.getEntityFQN(), assetRepository.getOnlySupportedFields(fields), ALL, true);
  }

  /**
   * The asset's owners and domains are copied onto the announcement at creation and
   * DomainSyncHandler keeps the domains in step, so a read never walks to the asset. It must not:
   * the stored entityLink keeps the name a rename leaves behind, and another asset can take that
   * name (ADR:2026-11-03-reading-an-entity-announcement-needs-view-on-its-asset).
   */
  @Override
  protected boolean requiresParentForInheritance(
      final Announcement announcement, final Fields fields) {
    return false;
  }

  @Override
  public void clearFields(Announcement announcement, Fields fields) {
    announcement.setOwners(fields.contains(FIELD_OWNERS) ? announcement.getOwners() : null);
    announcement.setDomains(fields.contains(FIELD_DOMAINS) ? announcement.getDomains() : null);
  }

  @Override
  public void storeRelationships(Announcement announcement) {
    storeOwners(announcement, announcement.getOwners());
    storeDomains(announcement, announcement.getDomains());

    EntityReference about = getAboutEntity(announcement);
    if (about != null) {
      addRelationship(
          about.getId(),
          announcement.getId(),
          about.getType(),
          ANNOUNCEMENT,
          Relationship.MENTIONED_IN);
    }
  }

  @Override
  protected List<EntityReference> getDomains(Announcement announcement) {
    return findFrom(announcement.getId(), ANNOUNCEMENT, Relationship.HAS, DOMAIN);
  }

  public void addDomainFilter(ListFilter filter, String domainFilter) {
    if (nullOrEmpty(domainFilter)) {
      return;
    }

    List<EntityReference> domains =
        Arrays.stream(domainFilter.split(","))
            .map(String::trim)
            .filter(domain -> !domain.isEmpty())
            .map(domain -> Entity.getEntityReferenceByName(DOMAIN, domain, NON_DELETED))
            .toList();

    if (!nullOrEmpty(domains)) {
      filter.addQueryParam("domainId", EntityUtil.getCommaSeparatedIdsFromRefs(domains));
    }
  }

  public void syncAnnouncementDomainsForEntity(
      UUID entityId, String entityType, List<EntityReference> newDomains) {
    List<CollectionDAO.EntityRelationshipRecord> records =
        daoCollection
            .relationshipDAO()
            .findTo(entityId, entityType, Relationship.MENTIONED_IN.ordinal(), ANNOUNCEMENT);

    if (records.isEmpty()) {
      return;
    }

    List<UUID> announcementIds =
        records.stream().map(CollectionDAO.EntityRelationshipRecord::getId).toList();
    List<String> announcementIdStrings = announcementIds.stream().map(UUID::toString).toList();

    daoCollection
        .relationshipDAO()
        .deleteToMany(announcementIdStrings, ANNOUNCEMENT, Relationship.HAS.ordinal(), DOMAIN);

    if (!nullOrEmpty(newDomains)) {
      for (EntityReference domain : newDomains) {
        daoCollection
            .relationshipDAO()
            .bulkInsertToRelationship(
                domain.getId(), announcementIds, DOMAIN, ANNOUNCEMENT, Relationship.HAS.ordinal());
      }
    }
  }

  @Override
  public AnnouncementUpdater getUpdater(
      Announcement original,
      Announcement updated,
      Operation operation,
      org.openmetadata.schema.type.change.ChangeSource changeSource) {
    return new AnnouncementUpdater(original, updated, operation, changeSource);
  }

  public class AnnouncementUpdater extends EntityUpdater {
    public AnnouncementUpdater(
        Announcement original,
        Announcement updated,
        Operation operation,
        org.openmetadata.schema.type.change.ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      // The target is fixed at creation: turning an entity announcement into a system one (e.g. by
      // dropping entityLink via PATCH) would bypass the admin check on system announcement writes.
      if (!Objects.equals(original.getEntityLink(), updated.getEntityLink())) {
        throw new IllegalArgumentException("entityLink cannot be changed after creation");
      }
      recordChange("startTime", original.getStartTime(), updated.getStartTime());
      recordChange("endTime", original.getEndTime(), updated.getEndTime());
      recordChange("type", original.getType(), updated.getType());
      recordChange("color", original.getColor(), updated.getColor());
      recordChange("customTypeName", original.getCustomTypeName(), updated.getCustomTypeName());
    }
  }

  private void inheritOwnersAndDomainsFromTargetEntity(Announcement announcement) {
    EntityReference about = getAboutEntity(announcement);
    if (about == null) {
      return;
    }

    if (nullOrEmpty(announcement.getOwners())) {
      try {
        announcement.setOwners(Entity.getOwners(about));
      } catch (Exception e) {
        LOG.debug(
            "Could not inherit owners for announcement {} from {}: {}",
            announcement.getId(),
            about.getFullyQualifiedName(),
            e.getMessage());
      }
    }

    if (nullOrEmpty(announcement.getDomains())) {
      try {
        EntityRepository<?> targetRepo = Entity.getEntityRepository(about.getType());
        Object targetEntity =
            targetRepo.get(null, about.getId(), targetRepo.getOnlySupportedFields(FIELD_DOMAINS));
        announcement.setDomains(extractDomainsFromEntity(targetEntity));
      } catch (Exception e) {
        LOG.debug(
            "Could not inherit domains for announcement {} from {}: {}",
            announcement.getId(),
            about.getFullyQualifiedName(),
            e.getMessage());
      }
    }
  }

  @SuppressWarnings("unchecked")
  private List<EntityReference> extractDomainsFromEntity(Object entity) {
    if (entity == null) {
      return null;
    }

    try {
      Object domains = entity.getClass().getMethod("getDomains").invoke(entity);
      if (domains instanceof List<?>) {
        return (List<EntityReference>) domains;
      }
    } catch (NoSuchMethodException e) {
      LOG.debug("Entity {} does not expose domains", entity.getClass().getSimpleName());
    } catch (Exception e) {
      LOG.debug("Failed to extract announcement domains: {}", e.getMessage());
    }

    return null;
  }

  /** One batch of the announcements {@code filter} matches, without their fields. */
  public List<Announcement> listBatch(ListFilter filter, int limit, int offset) {
    return JsonUtils.readObjects(dao.listAfter(filter, limit, offset), Announcement.class);
  }

  /**
   * The entity each announcement with an entityLink is about, keyed by announcement id, read from
   * the edge stored at creation: it follows the entity by id, so it survives a rename that leaves the
   * stored link behind.
   */
  public Map<UUID, EntityReference> getLinkedEntities(List<Announcement> announcements) {
    List<String> ids =
        announcements.stream()
            .filter(announcement -> !nullOrEmpty(announcement.getEntityLink()))
            .map(announcement -> announcement.getId().toString())
            .toList();
    Map<UUID, EntityReference> linked = new HashMap<>();
    if (!ids.isEmpty()) {
      for (CollectionDAO.EntityRelationshipObject edge :
          daoCollection.relationshipDAO().findFromBatch(ids, Relationship.MENTIONED_IN.ordinal())) {
        linked.put(
            UUID.fromString(edge.getToId()),
            new EntityReference()
                .withId(UUID.fromString(edge.getFromId()))
                .withType(edge.getFromEntity()));
      }
    }
    return linked;
  }

  private EntityReference getAboutEntity(Announcement announcement) {
    if (nullOrEmpty(announcement.getEntityLink())) {
      return null;
    }

    try {
      MessageParser.EntityLink entityLink =
          MessageParser.EntityLink.parse(announcement.getEntityLink());
      return EntityUtil.validateEntityLink(entityLink);
    } catch (Exception e) {
      LOG.warn(
          "Failed to resolve announcement target for {} from entityLink {}: {}",
          announcement.getId(),
          announcement.getEntityLink(),
          e.getMessage());
      return null;
    }
  }

  private static CollectionDAO.AnnouncementDAO initializeAnnouncementDao(Jdbi jdbi) {
    if (Entity.getJdbi() == null) {
      Entity.setJdbi(jdbi);
    }
    if (Entity.getCollectionDAO() == null) {
      Entity.setCollectionDAO(jdbi.onDemand(CollectionDAO.class));
    }
    return Entity.getCollectionDAO().announcementDAO();
  }
}
