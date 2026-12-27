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

package org.openmetadata.service.authoring;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.UriInfo;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.ContentDraftDAO.DraftRow;
import org.openmetadata.service.util.DescriptionSanitizer;
import org.openmetadata.service.util.RestUtil.PutResponse;

/**
 * Keeps the text people are working on apart from the published text. Every save names the state it
 * was edited from, so nobody overwrites text they have not seen.
 */
public final class ContentDraftService {
  private static final String DRAFT_CHANGED =
      "The draft was changed by someone else. Reload it and apply your edit again.";
  private static final String PUBLISHED_TEXT_CHANGED =
      "The published text was changed after this draft was started. Compare the two first.";

  private final CollectionDAO daoCollection;
  private final Clock clock;

  public ContentDraftService(CollectionDAO daoCollection, Clock clock) {
    this.daoCollection = daoCollection;
    this.clock = clock;
  }

  public ContentDraft get(String entityType, UUID id) {
    EntityInterface entity = AuthoredEntity.of(entityType).find(id);
    ContentDraft stored = findDraft(daoCollection, id);
    String publishedBase = baseOf(entity);
    return stored == null
        ? new ContentDraft()
            .withEntityId(id)
            .withContent(entity.getDescription())
            .withBase(publishedBase)
            .withPublishedBase(publishedBase)
        : stored.withPublishedBase(publishedBase);
  }

  public ContentDraft save(
      String entityType, UUID id, SaveContentDraft request, EntityReference author) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    return daoCollection.inTransaction(
        transaction -> save(transaction, authored, id, request, author));
  }

  /** Saves inside the caller's transaction, for a decision that changes the text with it. */
  ContentDraft save(
      CollectionDAO transaction,
      AuthoredEntity<?> authored,
      UUID id,
      SaveContentDraft request,
      EntityReference author) {
    String publishedBase = baseOf(authored.lock(transaction, id));
    ContentDraft stored = findDraft(transaction, id);
    requireUnchanged(stored, request, publishedBase);
    long now = clock.millis();
    ContentDraft draft =
        new ContentDraft()
            .withEntityId(id)
            .withContent(request.getContent())
            .withRevision(UUID.randomUUID().toString())
            .withBase(request.getBase())
            .withPublishedBase(publishedBase)
            .withStartedAt(stored == null ? now : stored.getStartedAt())
            .withUpdatedAt(now)
            .withUpdatedBy(author);
    store(transaction, authored.entityType(), draft, stored == null);
    reviews(transaction, authored, id).move(listOrEmpty(request.getMovedReviews()));
    return draft;
  }

  public void discard(String entityType, UUID id) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    daoCollection.useTransaction(
        transaction -> {
          authored.lock(transaction, id);
          transaction.contentDraftDAO().delete(id.toString());
          reviews(transaction, authored, id).discard();
        });
  }

  /** Whether the entity has text that is not published. */
  static boolean hasDraft(CollectionDAO dao, UUID id) {
    return findDraft(dao, id) != null;
  }

  /** Publishes the draft as the entity's next version. */
  public PutResponse<? extends EntityInterface<?>> publish(
      UriInfo uriInfo, String entityType, UUID id, String revision, String userName) {
    return publish(uriInfo, AuthoredEntity.of(entityType), id, revision, userName);
  }

  private <T extends EntityInterface<?>> PutResponse<T> publish(
      UriInfo uriInfo, AuthoredEntity<T> authored, UUID id, String revision, String userName) {
    ContentDraft draft = requireRevision(findDraft(daoCollection, id), revision);
    var repository = authored.repository();
    T original = repository.get(null, id, repository.getPutFields(), Include.NON_DELETED, false);
    if (!draft.getBase().equals(baseOf(original))) {
      throw new PreconditionFailedException(PUBLISHED_TEXT_CHANGED);
    }
    T updated = JsonUtils.deepCopy(original, authored.type());
    updated.setDescription(draft.getContent());
    // Checks the new text and links what it shows, as every other edit of the entity does.
    repository.prepareInternal(updated, true);
    PutResponse<T> response = repository.updateIfCurrent(uriInfo, original, updated, userName);
    // An accepted response waits for approval, so its text is not published yet.
    if (response.getStatus() != Status.ACCEPTED) {
      String publishedText = response.getEntity().getDescription();
      daoCollection.useTransaction(
          transaction -> settle(transaction, authored, draft, publishedText));
    }
    return response;
  }

  /** Settles a draft that holds nothing but the text the entity has now, however it got there. */
  public void settleIfPublished(String entityType, UUID id, String publishedText) {
    ContentDraft draft = findDraft(daoCollection, id);
    if (draft != null
        && Objects.equals(DescriptionSanitizer.sanitize(draft.getContent()), publishedText)) {
      daoCollection.useTransaction(
          transaction -> settle(transaction, AuthoredEntity.of(entityType), draft, publishedText));
    }
  }

  /**
   * Text typed while its earlier state was being published stays a draft of what is out now, which
   * is the text as it was stored: storing it takes out what is not allowed in a description.
   */
  void settle(
      CollectionDAO transaction,
      AuthoredEntity<?> authored,
      ContentDraft published,
      String publishedText) {
    UUID id = published.getEntityId();
    authored.lock(transaction, id);
    ContentDraft stored = findDraft(transaction, id);
    if (stored != null && stored.getRevision().equals(published.getRevision())) {
      transaction.contentDraftDAO().delete(id.toString());
      reviews(transaction, authored, id).publish(publishedText);
    } else if (stored != null && stored.getBase().equals(published.getBase())) {
      stored.withBase(baseOf(publishedText)).withStartedAt(clock.millis());
      store(transaction, authored.entityType(), stored, false);
      reviews(transaction, authored, id).publishEarlier(publishedText);
    }
  }

  private static void requireUnchanged(
      ContentDraft stored, SaveContentDraft request, String publishedBase) {
    String storedRevision = stored == null ? null : stored.getRevision();
    if (!Objects.equals(storedRevision, request.getRevision())) {
      throw new PreconditionFailedException(DRAFT_CHANGED);
    }
    boolean keepsBase = stored != null && stored.getBase().equals(request.getBase());
    if (!keepsBase && !publishedBase.equals(request.getBase())) {
      throw new PreconditionFailedException(PUBLISHED_TEXT_CHANGED);
    }
  }

  private static ContentDraft requireRevision(ContentDraft stored, String revision) {
    if (stored == null || !stored.getRevision().equals(revision)) {
      throw new PreconditionFailedException(DRAFT_CHANGED);
    }
    return stored;
  }

  private static ContentDraft findDraft(CollectionDAO dao, UUID id) {
    String json = dao.contentDraftDAO().find(id.toString());
    return json == null ? null : JsonUtils.readValue(json, ContentDraft.class);
  }

  private static void store(
      CollectionDAO transaction, String entityType, ContentDraft draft, boolean isNew) {
    DraftRow row =
        new DraftRow(
            draft.getEntityId().toString(),
            entityType,
            draft.getRevision(),
            JsonUtils.pojoToJson(draft));
    if (isNew) {
      transaction.contentDraftDAO().insert(row);
    } else {
      transaction.contentDraftDAO().update(row);
    }
  }

  private static DraftReviews reviews(
      CollectionDAO transaction, AuthoredEntity<?> authored, UUID id) {
    return new DraftReviews(new InlineReviewRows(transaction, authored.entityType()), id);
  }

  private static String baseOf(EntityInterface entity) {
    return baseOf(entity.getDescription());
  }

  private static String baseOf(String text) {
    return DigestUtils.sha256Hex(text == null ? "" : text);
  }
}
