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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.api.feed.CreateInlineReview;
import org.openmetadata.schema.api.feed.DecideInlineReviews;
import org.openmetadata.schema.api.feed.InlineReviewDecision;
import org.openmetadata.schema.api.feed.OpenReviewCount;
import org.openmetadata.schema.entity.feed.InlineReview;
import org.openmetadata.schema.entity.feed.InlineReviewKind;
import org.openmetadata.schema.entity.feed.InlineReviewReplacementType;
import org.openmetadata.schema.entity.feed.InlineReviewReply;
import org.openmetadata.schema.entity.feed.InlineReviewStatus;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.security.AuthorizationException;

/** Comments on, and suggested changes to, the text of an entity. */
public final class InlineReviewService {
  private static final Set<InlineReviewStatus> COMMENT_STATUSES =
      Set.of(InlineReviewStatus.OPEN, InlineReviewStatus.RESOLVED);
  private static final Set<InlineReviewStatus> SUGGESTION_STATUSES =
      Set.of(InlineReviewStatus.OPEN, InlineReviewStatus.ACCEPTED, InlineReviewStatus.REJECTED);

  private final CollectionDAO daoCollection;
  private final ContentDraftService drafts;
  private final Clock clock;

  public InlineReviewService(CollectionDAO daoCollection, ContentDraftService drafts, Clock clock) {
    this.daoCollection = daoCollection;
    this.drafts = drafts;
    this.clock = clock;
  }

  public List<InlineReview> list(String entityType, UUID entityId, int limit) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    authored.requireStored(entityId);
    return rows(daoCollection, authored).list(entityId, limit);
  }

  /** Entities with nothing open are left out. */
  public List<OpenReviewCount> countOpen(String entityType, List<UUID> entityIds) {
    return rows(daoCollection, AuthoredEntity.of(entityType)).countOpen(entityIds);
  }

  public InlineReview create(
      String entityType, UUID entityId, CreateInlineReview request, Reviewer author) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    requireContent(request);
    InlineReview review =
        new InlineReview()
            .withId(UUID.randomUUID())
            .withEntityId(entityId)
            .withKind(request.getKind())
            .withStatus(InlineReviewStatus.OPEN)
            .withAnchor(request.getAnchor())
            .withReplacement(request.getReplacement())
            .withReplacementType(request.getReplacementType())
            .withMessage(request.getMessage())
            .withEvidence(request.getEvidence())
            .withAuthor(author.reference())
            .withByAgent(author.isAgent())
            .withCreatedAt(clock.millis());
    daoCollection.useTransaction(
        transaction -> {
          authored.lock(transaction, entityId);
          rows(transaction, authored).insert(review);
        });
    return review;
  }

  /** Answers someone's own open comment with a change the agent suggests to the same words. */
  public InlineReview suggestAsAgent(
      String entityType, UUID entityId, UUID commentId, Reviewer asker, AgentEditor editor) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    InlineReview comment =
        findAll(rows(daoCollection, authored), entityId, List.of(commentId)).getFirst();
    requireAnswerable(comment, asker);
    // The draft is only for people who can edit it, so it may not show in an answer to others.
    String text =
        asker.canEdit()
            ? drafts.get(entityType, entityId).getContent()
            : authored.find(entityId).getDescription();
    AgentEditor.Edit edit =
        editor.edit(comment.getMessage(), comment.getAnchor(), nullOrEmpty(text) ? "" : text);
    CreateInlineReview suggestion =
        new CreateInlineReview()
            .withKind(InlineReviewKind.SUGGESTION)
            .withAnchor(comment.getAnchor())
            .withReplacement(edit.replacement())
            .withMessage(edit.reason());
    return create(entityType, entityId, suggestion, Reviewer.agent());
  }

  private static void requireAnswerable(InlineReview comment, Reviewer asker) {
    if (comment.getKind() != InlineReviewKind.COMMENT || !isOpen(comment)) {
      throw new IllegalArgumentException("Only an open comment can be given to the agent");
    }
    if (!asker.wrote(comment.getAuthor())) {
      throw new AuthorizationException("Only the author of a comment can give it to the agent");
    }
  }

  public InlineReview reply(
      String entityType, UUID entityId, UUID reviewId, String message, Reviewer author) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    return daoCollection.inTransaction(
        transaction -> {
          authored.lock(transaction, entityId);
          InlineReviewRows rows = rows(transaction, authored);
          InlineReview review = findAll(rows, entityId, List.of(reviewId)).getFirst();
          List<InlineReviewReply> replies = new ArrayList<>(review.getReplies());
          replies.add(
              new InlineReviewReply()
                  .withId(UUID.randomUUID())
                  .withMessage(message)
                  .withAuthor(author.reference())
                  .withCreatedAt(clock.millis()));
          rows.update(review.withReplies(replies));
          return review;
        });
  }

  /** Decides every named item or none, together with the text the decision leaves. */
  public InlineReviewDecision decide(
      String entityType, UUID entityId, DecideInlineReviews request, Reviewer decider) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    return daoCollection.inTransaction(
        transaction -> {
          authored.lock(transaction, entityId);
          InlineReviewRows rows = rows(transaction, authored);
          List<InlineReview> reviews = findAll(rows, entityId, request.getIds());
          reviews.forEach(review -> requireDecidable(review, request, decider));
          ContentDraft draft =
              request.getDraft() == null
                  ? null
                  : saveDraft(transaction, authored, entityId, request.getDraft(), decider);
          reviews.forEach(review -> rows.update(decided(review, request.getStatus(), decider)));
          return new InlineReviewDecision().withReviews(reviews).withDraft(draft);
        });
  }

  private ContentDraft saveDraft(
      CollectionDAO transaction,
      AuthoredEntity<?> authored,
      UUID entityId,
      SaveContentDraft draft,
      Reviewer decider) {
    if (!decider.mayDecideSuggestions()) {
      throw new AuthorizationException("Only a person who can edit this text can change it");
    }
    return drafts.save(transaction, authored, entityId, draft, decider.reference());
  }

  private InlineReview decided(InlineReview review, InlineReviewStatus status, Reviewer decider) {
    boolean isOpen = status == InlineReviewStatus.OPEN;
    return review
        .withStatus(status)
        .withDecidedBy(isOpen ? null : decider.reference())
        .withDecidedAt(isOpen ? null : clock.millis());
  }

  private static void requireDecidable(
      InlineReview review, DecideInlineReviews request, Reviewer decider) {
    InlineReviewStatus status = request.getStatus();
    boolean isComment = review.getKind() == InlineReviewKind.COMMENT;
    if (!(isComment ? COMMENT_STATUSES : SUGGESTION_STATUSES).contains(status)) {
      throw new IllegalArgumentException(
          String.format("A %s cannot be %s", review.getKind().value(), status.value()));
    }
    boolean isAllowed =
        decider.mayDecideSuggestions() || (isComment && decider.wrote(review.getAuthor()));
    if (!isAllowed) {
      throw new AuthorizationException(
          String.format("You are not allowed to decide this %s", review.getKind().value()));
    }
    if (review.getStatus() == status || (!isOpen(review) && status != InlineReviewStatus.OPEN)) {
      throw new PreconditionFailedException(
          String.format("This %s was already decided", review.getKind().value()));
    }
    requireText(review, request);
  }

  /** Accepting a suggestion, and undoing that, changes the text, so the text must come along. */
  private static void requireText(InlineReview review, DecideInlineReviews request) {
    boolean changesText =
        request.getStatus() == InlineReviewStatus.ACCEPTED
            || review.getStatus() == InlineReviewStatus.ACCEPTED;
    if (changesText && request.getDraft() == null) {
      throw new IllegalArgumentException(
          "Accepting a suggestion, or undoing that, needs the text it leaves");
    }
  }

  private static boolean isOpen(InlineReview review) {
    return review.getStatus() == InlineReviewStatus.OPEN;
  }

  private static void requireContent(CreateInlineReview request) {
    boolean isComment = request.getKind() == InlineReviewKind.COMMENT;
    if (isComment && (nullOrEmpty(request.getMessage()) || request.getMessage().isBlank())) {
      throw new IllegalArgumentException("A comment needs a message");
    }
    if (!isComment && request.getReplacement() == null) {
      throw new IllegalArgumentException("A suggestion needs the text it proposes");
    }
    if (nullOrEmpty(request.getAnchor().getQuote())
        && (isComment || request.getReplacement().isEmpty())) {
      throw new IllegalArgumentException("Name the words this is about");
    }
    if (request.getReplacementType() == InlineReviewReplacementType.BLOCKS
        && (isComment || !nullOrEmpty(request.getAnchor().getQuote()))) {
      throw new IllegalArgumentException("Only a suggestion that takes no words away adds blocks");
    }
  }

  private static List<InlineReview> findAll(
      InlineReviewRows rows, UUID entityId, List<UUID> requested) {
    List<UUID> ids = requested.stream().distinct().toList();
    List<InlineReview> reviews = rows.find(entityId, ids);
    if (reviews.size() != ids.size()) {
      throw EntityNotFoundException.byMessage(
          String.format("Some of the comments or suggestions %s no longer exist", ids));
    }
    return reviews;
  }

  private static InlineReviewRows rows(CollectionDAO dao, AuthoredEntity<?> authored) {
    return new InlineReviewRows(dao, authored.entityType());
  }
}
