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

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.data.MovedInlineReview;
import org.openmetadata.schema.entity.feed.InlineReview;
import org.openmetadata.schema.entity.feed.InlineReviewAnchor;
import org.openmetadata.schema.entity.feed.InlineReviewKind;

/**
 * Keeps the place of comments and suggestions in the draft apart from their place in the published
 * text, because the words around them would tell a reader what the draft says.
 */
record DraftReviews(InlineReviewRows rows, UUID entityId) {
  // The editor puts U+FFFC where a block without words is, and blocks are parted differently.
  private static final Pattern NOT_WORDS = Pattern.compile("[\\s\\u00A0\\uFFFC]+");

  static boolean isShownTo(InlineReview review, Reviewer reader) {
    return reader.isEditor() || !isOnDraft(review);
  }

  /** The review as an answer to {@code reader} gives it. Not to be stored again. */
  static InlineReview asSeenBy(InlineReview review, Reviewer reader) {
    InlineReviewAnchor anchor = reader.isEditor() ? placeInDraft(review) : review.getAnchor();
    return review.withAnchor(anchor).withDraftAnchor(null);
  }

  static boolean isIn(String text, InlineReviewAnchor anchor) {
    String published = nullOrEmpty(text) ? "" : ArticleMarkdown.parse(text).wholeText();
    return wordsOf(published)
        .contains(
            wordsOf(anchor.getPrefix()) + wordsOf(anchor.getQuote()) + wordsOf(anchor.getSuffix()));
  }

  /** A comment that names no words, nor a place between any, is about the text as a whole. */
  static boolean isOnWholeText(InlineReviewKind kind, InlineReviewAnchor anchor) {
    return kind == InlineReviewKind.COMMENT
        && nullOrEmpty(anchor.getQuote())
        && nullOrEmpty(anchor.getPrefix())
        && nullOrEmpty(anchor.getSuffix());
  }

  static boolean isOnWholeText(InlineReview review) {
    return isOnWholeText(review.getKind(), review.getAnchor());
  }

  void move(List<MovedInlineReview> moved) {
    Map<UUID, InlineReviewAnchor> places =
        moved.stream()
            .collect(
                Collectors.toMap(
                    MovedInlineReview::getId,
                    MovedInlineReview::getAnchor,
                    (first, second) -> second));
    rows.find(entityId, List.copyOf(places.keySet())).stream()
        .filter(review -> !isOnWholeText(review))
        .forEach(review -> rows.update(review.withDraftAnchor(places.get(review.getId()))));
  }

  /** The draft is the published text now, so every place in it is a place in what readers see. */
  void publish(String publishedText) {
    for (InlineReview review : rows.findOnDraft(entityId)) {
      InlineReviewAnchor place = placeInDraft(review);
      rows.update(
          review
              .withAnchor(place)
              .withDraftAnchor(null)
              .withOnDraft(isOnDraft(review) && !isIn(publishedText, place)));
    }
  }

  /** An earlier state of the draft was published: only what is about words it has moves along. */
  void publishEarlier(String publishedText) {
    for (InlineReview review : rows.findOnDraft(entityId)) {
      InlineReviewAnchor place = placeInDraft(review);
      // An agent's comment on a whole draft may be about words that are still not published.
      if (!isOnWholeText(review) && isIn(publishedText, place)) {
        rows.update(review.withAnchor(place).withOnDraft(false));
      }
    }
  }

  void discard() {
    rows.findOnDraft(entityId).forEach(review -> rows.update(review.withDraftAnchor(null)));
  }

  private static InlineReviewAnchor placeInDraft(InlineReview review) {
    return review.getDraftAnchor() == null ? review.getAnchor() : review.getDraftAnchor();
  }

  private static boolean isOnDraft(InlineReview review) {
    return Boolean.TRUE.equals(review.getOnDraft());
  }

  private static String wordsOf(String text) {
    return text == null ? "" : NOT_WORDS.matcher(text).replaceAll("");
  }
}
