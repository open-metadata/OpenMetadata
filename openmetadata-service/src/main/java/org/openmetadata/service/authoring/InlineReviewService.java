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

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response.Status;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.openmetadata.schema.EntityInterface;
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
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.util.DescriptionSanitizer;

/** Comments on, and suggested changes to, the text of an entity. */
public final class InlineReviewService {
  private static final Set<InlineReviewStatus> COMMENT_STATUSES =
      Set.of(InlineReviewStatus.OPEN, InlineReviewStatus.RESOLVED);
  private static final Set<InlineReviewStatus> SUGGESTION_STATUSES =
      Set.of(InlineReviewStatus.OPEN, InlineReviewStatus.ACCEPTED, InlineReviewStatus.REJECTED);

  /** A thread is stored as one row, and an article is read with all of its threads. */
  private static final int MAX_REPLIES = 500;

  private final CollectionDAO daoCollection;
  private final ContentDraftService drafts;
  private final Clock clock;

  public InlineReviewService(CollectionDAO daoCollection, ContentDraftService drafts, Clock clock) {
    this.daoCollection = daoCollection;
    this.drafts = drafts;
    this.clock = clock;
  }

  /** Without the ones about words that only the draft has, for a reader who may not see it. */
  public List<InlineReview> list(String entityType, UUID entityId, int limit, Reviewer reader) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    authored.requireStored(entityId);
    InlineReviewRows rows = rows(daoCollection, authored);
    List<InlineReview> listed =
        reader.isEditor() ? rows.list(entityId, limit) : rows.listPublished(entityId, limit);
    return listed.stream().map(review -> DraftReviews.asSeenBy(review, reader)).toList();
  }

  /** Counts what {@link #list} shows the reader. Entities with nothing open are left out. */
  public List<OpenReviewCount> countOpen(
      String entityType, List<UUID> entityIds, Predicate<UUID> isEditor) {
    return rows(daoCollection, AuthoredEntity.of(entityType)).countOpen(entityIds, isEditor);
  }

  public InlineReview create(
      String entityType, UUID entityId, CreateInlineReview request, Reviewer author) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    requireContent(request);
    InlineReview review = newReview(entityId, request, author);
    daoCollection.useTransaction(
        transaction -> {
          EntityInterface<?> entity = authored.lock(transaction, entityId);
          boolean isOnDraft =
              author.isEditor()
                  && ContentDraftService.hasDraft(transaction, entityId)
                  && !DraftReviews.isIn(entity.getDescription(), request.getAnchor());
          rows(transaction, authored).insert(review.withOnDraft(isOnDraft));
        });
    return review;
  }

  private InlineReview newReview(UUID entityId, CreateInlineReview request, Reviewer author) {
    return new InlineReview()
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
  }

  /**
   * Answers someone's own open comment: with a change to the same words or a remark on them, or,
   * when it is about the whole text, with what the agent has to say about any of it.
   */
  public List<InlineReview> answerAsAgent(
      String entityType, UUID entityId, UUID commentId, Reviewer asker, AgentEditor editor) {
    AuthoredEntity<?> authored = AuthoredEntity.of(entityType);
    InlineReview comment =
        DraftReviews.asSeenBy(
            findAll(rows(daoCollection, authored), entityId, List.of(commentId), asker).getFirst(),
            asker);
    requireAnswerable(comment, asker);
    ContentDraft draft = asker.isEditor() ? drafts.get(entityType, entityId) : null;
    String text = draft == null ? authored.find(entityId).getDescription() : draft.getContent();
    // The agent read the draft, so its answer may repeat it to people who can't see the draft.
    boolean isOnDraft = draft != null && draft.getRevision() != null;
    Reviewer agent = Reviewer.agent();
    List<InlineReview> answers =
        ask(editor, comment, nullOrEmpty(text) ? "" : text).stream()
            .map(answer -> newReview(entityId, answer, agent).withOnDraft(isOnDraft))
            .toList();
    daoCollection.useTransaction(
        transaction -> {
          String published = authored.lock(transaction, entityId).getDescription();
          boolean isPublished =
              isOnDraft && Objects.equals(DescriptionSanitizer.sanitize(text), published);
          answers.stream()
              .map(answer -> isPublished ? withPlaceIn(published, answer) : answer)
              .forEach(rows(transaction, authored)::insert);
        });
    return answers;
  }

  /** Readers have the text the agent read by now, so what it says about that text is for them. */
  private static InlineReview withPlaceIn(String published, InlineReview answer) {
    return answer.withOnDraft(!DraftReviews.isIn(published, answer.getAnchor()));
  }

  private static List<CreateInlineReview> ask(
      AgentEditor editor, InlineReview comment, String text) {
    return DraftReviews.isOnWholeText(comment)
        ? editor.review(comment.getMessage(), text)
        : List.of(editor.edit(comment.getMessage(), comment.getAnchor(), text));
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
          InlineReview review = findAll(rows, entityId, List.of(reviewId), author).getFirst();
          List<InlineReviewReply> replies = new ArrayList<>(review.getReplies());
          if (replies.size() >= MAX_REPLIES) {
            throw new IllegalArgumentException(
                "This thread has " + MAX_REPLIES + " replies. Start a new one.");
          }
          replies.add(
              new InlineReviewReply()
                  .withId(UUID.randomUUID())
                  .withMessage(message)
                  .withAuthor(author.reference())
                  .withCreatedAt(clock.millis()));
          rows.update(review.withReplies(replies));
          return DraftReviews.asSeenBy(review, author);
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
          findAll(rows, entityId, request.getIds(), decider)
              .forEach(review -> requireDecidable(review, request, decider));
          ContentDraft draft =
              request.getDraft() == null
                  ? null
                  : saveDraft(transaction, authored, entityId, request.getDraft(), decider);
          // Read again, because saving the text may have moved them.
          List<InlineReview> reviews = findAll(rows, entityId, request.getIds(), decider);
          reviews.forEach(review -> rows.update(decided(review, request.getStatus(), decider)));
          return new InlineReviewDecision()
              .withReviews(
                  reviews.stream().map(review -> DraftReviews.asSeenBy(review, decider)).toList())
              .withDraft(draft);
        });
  }

  private ContentDraft saveDraft(
      CollectionDAO transaction,
      AuthoredEntity<?> authored,
      UUID entityId,
      SaveContentDraft draft,
      Reviewer decider) {
    if (!decider.isEditor()) {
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
    requireAllowed(review, decider);
    if (review.getStatus() == status || (!isOpen(review) && status != InlineReviewStatus.OPEN)) {
      throw new WebApplicationException(
          String.format("This %s was already decided", review.getKind().value()), Status.CONFLICT);
    }
    requireText(review, request);
  }

  private static void requireAllowed(InlineReview review, Reviewer decider) {
    boolean isComment = review.getKind() == InlineReviewKind.COMMENT;
    boolean isAllowed =
        isComment
            ? decider.isEditor() || decider.wrote(review.getAuthor())
            : decider.decidesSuggestions();
    if (!isAllowed) {
      throw new AuthorizationException(
          isComment
              ? "Only people who can edit this text, or the author, can resolve this comment"
              : "Only an owner who can edit this text can decide on this suggestion");
    }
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
    boolean namesNothing =
        isComment
            ? !DraftReviews.isOnWholeText(request.getKind(), request.getAnchor())
            : request.getReplacement().isEmpty();
    if (nullOrEmpty(request.getAnchor().getQuote()) && namesNothing) {
      throw new IllegalArgumentException("Name the words this is about");
    }
    if (request.getReplacementType() == InlineReviewReplacementType.BLOCKS
        && (isComment || !nullOrEmpty(request.getAnchor().getQuote()))) {
      throw new IllegalArgumentException("Only a suggestion that takes no words away adds blocks");
    }
  }

  /** One that {@code reader} may not see is treated as one that is not there. */
  private static List<InlineReview> findAll(
      InlineReviewRows rows, UUID entityId, List<UUID> requested, Reviewer reader) {
    List<UUID> ids = requested.stream().distinct().toList();
    List<InlineReview> reviews =
        rows.find(entityId, ids).stream()
            .filter(review -> DraftReviews.isShownTo(review, reader))
            .toList();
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
