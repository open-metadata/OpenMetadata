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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.util.List;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;

/** Comments on, and suggested changes to, the text of an entity. */
public interface InlineReviewDAO {
  record ReviewRow(
      String id, String entityId, String entityType, String status, long createdAt, String json) {}

  record OpenReviews(String entityId, int total, int published) {}

  /** Open threads first, so that a limit never hides one that still needs a decision. */
  @SqlQuery(
      "SELECT json FROM inline_review WHERE entityId = :entityId "
          + "ORDER BY CASE WHEN status = 'Open' THEN 0 ELSE 1 END, createdAt DESC, id LIMIT :limit")
  List<String> list(@Bind("entityId") String entityId, @Bind("limit") int limit);

  /** As {@link #list}, without the threads about words that only the draft has. */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT json FROM inline_review WHERE entityId = :entityId "
              + "AND COALESCE(json ->> '$.onDraft', 'false') != 'true' "
              + "ORDER BY CASE WHEN status = 'Open' THEN 0 ELSE 1 END, createdAt DESC, id LIMIT :limit",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT json FROM inline_review WHERE entityId = :entityId "
              + "AND COALESCE(json ->> 'onDraft', 'false') != 'true' "
              + "ORDER BY CASE WHEN status = 'Open' THEN 0 ELSE 1 END, createdAt DESC, id LIMIT :limit",
      connectionType = POSTGRES)
  List<String> listPublished(@Bind("entityId") String entityId, @Bind("limit") int limit);

  /** The threads whose place in the draft differs from their place in the published text. */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT json FROM inline_review WHERE entityId = :entityId "
              + "AND (json ->> '$.onDraft' = 'true' OR json -> '$.draftAnchor' IS NOT NULL)",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT json FROM inline_review WHERE entityId = :entityId "
              + "AND (json ->> 'onDraft' = 'true' OR json -> 'draftAnchor' IS NOT NULL)",
      connectionType = POSTGRES)
  List<String> findOnDraft(@Bind("entityId") String entityId);

  @SqlQuery("SELECT json FROM inline_review WHERE entityId = :entityId AND id IN (<ids>)")
  List<String> findByIds(@Bind("entityId") String entityId, @BindList("ids") List<String> ids);

  /** With how many of them are not about words that only the draft has. */
  @ConnectionAwareSqlQuery(
      value =
          "SELECT entityId, COUNT(*) AS total, "
              + "COUNT(CASE WHEN COALESCE(json ->> '$.onDraft', 'false') != 'true' THEN 1 END) AS published "
              + "FROM inline_review WHERE entityId IN (<entityIds>) AND status = 'Open' GROUP BY entityId",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT entityId, COUNT(*) AS total, "
              + "COUNT(CASE WHEN COALESCE(json ->> 'onDraft', 'false') != 'true' THEN 1 END) AS published "
              + "FROM inline_review WHERE entityId IN (<entityIds>) AND status = 'Open' GROUP BY entityId",
      connectionType = POSTGRES)
  @RegisterConstructorMapper(OpenReviews.class)
  List<OpenReviews> countOpen(@BindList("entityIds") List<String> entityIds);

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO inline_review(id, entityId, entityType, status, createdAt, json) "
              + "VALUES (:id, :entityId, :entityType, :status, :createdAt, :json)",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO inline_review(id, entityId, entityType, status, createdAt, json) "
              + "VALUES (:id, :entityId, :entityType, :status, :createdAt, :json :: jsonb)",
      connectionType = POSTGRES)
  void insert(@BindMethods ReviewRow row);

  @ConnectionAwareSqlUpdate(
      value = "UPDATE inline_review SET status = :status, json = :json WHERE id = :id",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value = "UPDATE inline_review SET status = :status, json = :json :: jsonb WHERE id = :id",
      connectionType = POSTGRES)
  void update(@BindMethods ReviewRow row);

  @SqlUpdate("DELETE FROM inline_review WHERE entityId = :entityId")
  void deleteByEntity(@Bind("entityId") String entityId);
}
