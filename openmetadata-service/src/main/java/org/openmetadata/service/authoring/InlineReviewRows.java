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
import java.util.UUID;
import java.util.function.Predicate;
import org.openmetadata.schema.api.feed.OpenReviewCount;
import org.openmetadata.schema.entity.feed.InlineReview;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.InlineReviewDAO.OpenReviews;
import org.openmetadata.service.jdbi3.InlineReviewDAO.ReviewRow;

/** Reads and writes comments and suggestions of one type of entity. */
record InlineReviewRows(CollectionDAO dao, String entityType) {

  List<InlineReview> list(UUID entityId, int limit) {
    return JsonUtils.readObjects(
        dao.inlineReviewDAO().list(entityId.toString(), limit), InlineReview.class);
  }

  List<InlineReview> listPublished(UUID entityId, int limit) {
    return JsonUtils.readObjects(
        dao.inlineReviewDAO().listPublished(entityId.toString(), limit), InlineReview.class);
  }

  List<InlineReview> findOnDraft(UUID entityId) {
    return JsonUtils.readObjects(
        dao.inlineReviewDAO().findOnDraft(entityId.toString()), InlineReview.class);
  }

  List<InlineReview> find(UUID entityId, List<UUID> ids) {
    return nullOrEmpty(ids)
        ? List.of()
        : JsonUtils.readObjects(
            dao.inlineReviewDAO()
                .findByIds(entityId.toString(), ids.stream().map(UUID::toString).toList()),
            InlineReview.class);
  }

  /** Only for an entity where it makes a difference is it asked whether the reader edits it. */
  List<OpenReviewCount> countOpen(List<UUID> entityIds, Predicate<UUID> isEditor) {
    return nullOrEmpty(entityIds)
        ? List.of()
        : dao.inlineReviewDAO().countOpen(entityIds.stream().map(UUID::toString).toList()).stream()
            .map(open -> toCount(open, isEditor))
            .filter(open -> open.getCount() > 0)
            .toList();
  }

  private static OpenReviewCount toCount(OpenReviews open, Predicate<UUID> isEditor) {
    UUID entityId = UUID.fromString(open.entityId());
    boolean seesAll = open.total() == open.published() || isEditor.test(entityId);
    return new OpenReviewCount()
        .withEntityId(entityId)
        .withCount(seesAll ? open.total() : open.published());
  }

  void insert(InlineReview review) {
    dao.inlineReviewDAO().insert(toRow(review));
  }

  void update(InlineReview review) {
    dao.inlineReviewDAO().update(toRow(review));
  }

  private ReviewRow toRow(InlineReview review) {
    return new ReviewRow(
        review.getId().toString(),
        review.getEntityId().toString(),
        entityType,
        review.getStatus().value(),
        review.getCreatedAt(),
        JsonUtils.pojoToJson(review));
  }
}
