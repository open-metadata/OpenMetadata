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

import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;

/** Unpublished text, one row per entity. Writers hold the entity's row lock. */
public interface ContentDraftDAO {
  record DraftRow(String entityId, String entityType, String revision, String json) {}

  @SqlQuery("SELECT json FROM content_draft WHERE entityId = :entityId")
  String find(@Bind("entityId") String entityId);

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO content_draft(entityId, entityType, revision, json) "
              + "VALUES (:entityId, :entityType, :revision, :json)",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO content_draft(entityId, entityType, revision, json) "
              + "VALUES (:entityId, :entityType, :revision, :json :: jsonb)",
      connectionType = POSTGRES)
  void insert(@BindMethods DraftRow row);

  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE content_draft SET revision = :revision, json = :json WHERE entityId = :entityId",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "UPDATE content_draft SET revision = :revision, json = :json :: jsonb "
              + "WHERE entityId = :entityId",
      connectionType = POSTGRES)
  void update(@BindMethods DraftRow row);

  @SqlUpdate("DELETE FROM content_draft WHERE entityId = :entityId")
  void delete(@Bind("entityId") String entityId);
}
