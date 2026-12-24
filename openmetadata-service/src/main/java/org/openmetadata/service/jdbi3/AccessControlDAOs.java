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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.ORGANIZATION_NAME;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMap;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.api.events.TypedEvent;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.events.FailedEvent;
import org.openmetadata.schema.entity.events.FailedEventResponse;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.UsageDetails;
import org.openmetadata.schema.type.UsageStats;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.service.events.ChangeEventMasking;
import org.openmetadata.service.jdbi3.AccessControlDAOs.UsageDAO.UsageDetailsMapper;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlBatch;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.ChangeEventJsonUtils;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.jdbi.BindFQN;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindUUID;

public interface AccessControlDAOs {
  @CreateSqlObject
  RoleDAO roleDAO();

  @CreateSqlObject
  UserDAO userDAO();

  @CreateSqlObject
  UserPreferencesDAO userPreferencesDAO();

  @CreateSqlObject
  TeamDAO teamDAO();

  @CreateSqlObject
  PersonaDAO personaDAO();

  @CreateSqlObject
  UsageDAO usageDAO();

  @CreateSqlObject
  TopicDAO topicDAO();

  @CreateSqlObject
  ChangeEventDAO changeEventDAO();

  @CreateSqlObject
  TypeEntityDAO typeEntityDAO();

  interface RoleDAO extends EntityDAO<Role> {
    @Override
    default String getTableName() {
      return "role_entity";
    }

    @Override
    default Class<Role> getEntityClass() {
      return Role.class;
    }
  }

  record PersonaUserCount(UUID personaId, int userCount) {}

  interface PersonaDAO extends EntityDAO<Persona> {
    // The system default counts only users who resolve to it: no default of their own and not
    // exactly one persona across their Groups.
    // ADR:2026-12-17-a-users-default-persona-falls-back-to-their-team-persona
    @SqlQuery(
        """
        SELECT assigned.personaId, COUNT(DISTINCT assigned.userId) AS userCount
        FROM (
          SELECT fromId AS personaId, toId AS userId FROM entity_relationship
          WHERE fromEntity = 'persona' AND toEntity = 'user'
            AND relation IN (:appliedTo, :defaultsTo) AND fromId IN (<personaIds>)
          UNION ALL
          SELECT tp.toId AS personaId, tu.toId AS userId
          FROM entity_relationship tp
          JOIN team_entity team ON team.id = tp.fromId AND team.deleted = FALSE
          JOIN entity_relationship tu ON tu.fromId = tp.fromId
            AND tu.fromEntity = 'team' AND tu.toEntity = 'user' AND tu.relation = :has
          JOIN user_entity member ON member.id = tu.toId AND member.isBot = FALSE
          WHERE tp.fromEntity = 'team' AND tp.toEntity = 'persona' AND tp.relation = :has
            AND tp.toId IN (<personaIds>)
          UNION ALL
          SELECT :systemDefaultId AS personaId, member.id AS userId FROM user_entity member
          WHERE :systemDefaultId IN (<personaIds>) AND member.isBot = FALSE AND NOT EXISTS (
            SELECT 1 FROM entity_relationship defaults
            WHERE defaults.fromEntity = 'persona' AND defaults.toEntity = 'user'
              AND defaults.toId = member.id AND defaults.relation = :defaultsTo
          ) AND member.id NOT IN (
            SELECT tu.toId FROM entity_relationship tu
            JOIN team_entity team ON team.id = tu.fromId AND team.deleted = FALSE
            JOIN entity_relationship tp ON tp.fromId = tu.fromId
              AND tp.fromEntity = 'team' AND tp.toEntity = 'persona' AND tp.relation = :has
            WHERE tu.fromEntity = 'team' AND tu.toEntity = 'user' AND tu.relation = :has
            GROUP BY tu.toId
            HAVING COUNT(DISTINCT tp.toId) = 1
          )
        ) assigned
        JOIN user_entity activeUser ON activeUser.id = assigned.userId AND activeUser.deleted = FALSE
        GROUP BY assigned.personaId
        """)
    @RegisterConstructorMapper(PersonaUserCount.class)
    List<PersonaUserCount> countEffectiveUsers(
        @BindList("personaIds") List<String> personaIds,
        @Bind("systemDefaultId") String systemDefaultId,
        @Bind("appliedTo") int appliedTo,
        @Bind("defaultsTo") int defaultsTo,
        @Bind("has") int has);

    @Override
    default String getTableName() {
      return "persona_entity";
    }

    @Override
    default Class<Persona> getEntityClass() {
      return Persona.class;
    }

    @Override
    default boolean supportsSoftDelete() {
      return false;
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM persona_entity WHERE JSON_EXTRACT(json, '$.default') = true LIMIT 1",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM persona_entity WHERE json->>'default' = 'true' LIMIT 1",
        connectionType = POSTGRES)
    String findDefaultPersona();

    @ConnectionAwareSqlQuery(
        value =
            "SELECT id FROM persona_entity WHERE JSON_EXTRACT(json, '$.default') = true AND id != :excludeId",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id FROM persona_entity WHERE json->>'default' = 'true' AND id != :excludeId",
        connectionType = POSTGRES)
    List<String> findOtherDefaultPersonaIds(@Bind("excludeId") String excludeId);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, '$.fullyQualifiedName')) AS fqn "
                + "FROM persona_entity "
                + "WHERE JSON_EXTRACT(json, '$.default') = true AND id != :excludeId",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id, json->>'fullyQualifiedName' AS fqn FROM persona_entity "
                + "WHERE json->>'default' = 'true' AND id != :excludeId",
        connectionType = POSTGRES)
    @RegisterRowMapper(EntityDAO.EntityIdFqnPairMapper.class)
    List<EntityDAO.EntityIdFqnPair> findOtherDefaultPersonaIdsWithFqn(
        @Bind("excludeId") String excludeId);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE persona_entity SET json = JSON_SET(json, '$.default', false) WHERE JSON_EXTRACT(json, '$.default') = true AND id != :excludeId",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE persona_entity SET json = jsonb_set(json, '{default}', 'false') WHERE json->>'default' = 'true' AND id != :excludeId",
        connectionType = POSTGRES)
    void unsetOtherDefaultPersonas(@Bind("excludeId") String excludeId);
  }

  interface TeamDAO extends EntityDAO<Team> {
    @Override
    default String getTableName() {
      return "team_entity";
    }

    @Override
    default Class<Team> getEntityClass() {
      return Team.class;
    }

    @Override
    default int listCount(ListFilter filter) {
      String parentTeam = filter.getQueryParam("parentTeam");
      String isJoinable = filter.getQueryParam("isJoinable");
      String condition = filter.getCondition();
      if (parentTeam != null) {
        // validate parent team
        Team team = findEntityByName(parentTeam, Include.ALL);
        if (ORGANIZATION_NAME.equals(team.getName())) {
          // All the teams without parents should come under "organization" team
          condition =
              String.format(
                  "%s AND id NOT IN ( (SELECT '%s') UNION (SELECT toId FROM entity_relationship WHERE fromId!='%s' AND fromEntity='team' AND toEntity='team' AND relation=%d) )",
                  condition, team.getId(), team.getId(), Relationship.PARENT_OF.ordinal());
        } else {
          condition =
              String.format(
                  "%s AND id IN (SELECT toId FROM entity_relationship WHERE fromId='%s' AND fromEntity='team' AND toEntity='team' AND relation=%d)",
                  condition, team.getId(), Relationship.PARENT_OF.ordinal());
        }
      }
      String mySqlCondition = condition;
      String postgresCondition = condition;
      if (isJoinable != null) {
        mySqlCondition =
            String.format(
                "%s AND JSON_EXTRACT(json, '$.isJoinable') = :isJoinable ", mySqlCondition);
        postgresCondition =
            String.format(
                "%s AND ((json#>'{isJoinable}')::boolean)  = :isJoinable ", postgresCondition);
      }

      return listCount(
          getTableName(),
          getNameHashColumn(),
          filter.getQueryParams(),
          mySqlCondition,
          postgresCondition);
    }

    @Override
    default List<String> listBefore(
        ListFilter filter, int limit, String beforeName, String beforeId) {
      String parentTeam = filter.getQueryParam("parentTeam");
      String isJoinable = filter.getQueryParam("isJoinable");
      String condition = filter.getCondition();
      if (parentTeam != null) {
        // validate parent team
        Team team = findEntityByName(parentTeam, Include.ALL);
        if (ORGANIZATION_NAME.equals(team.getName())) {
          // All the parentless teams should come under "organization" team
          condition =
              String.format(
                  "%s AND id NOT IN ( (SELECT '%s') UNION (SELECT toId FROM entity_relationship WHERE fromId!='%s' AND fromEntity='team' AND toEntity='team' AND relation=%d) )",
                  condition, team.getId(), team.getId(), Relationship.PARENT_OF.ordinal());
        } else {
          condition =
              String.format(
                  "%s AND id IN (SELECT toId FROM entity_relationship WHERE fromId='%s' AND fromEntity='team' AND toEntity='team' AND relation=%d)",
                  condition, team.getId(), Relationship.PARENT_OF.ordinal());
        }
      }
      String mySqlCondition = condition;
      String postgresCondition = condition;
      if (isJoinable != null) {
        mySqlCondition =
            String.format(
                "%s AND JSON_EXTRACT(json, '$.isJoinable') = :isJoinable ", mySqlCondition);
        postgresCondition =
            String.format(
                "%s AND ((json#>'{isJoinable}')::boolean)  = :isJoinable ", postgresCondition);
      }

      // Quoted name is stored in fullyQualifiedName column and not in the name column
      beforeName =
          Optional.ofNullable(beforeName).map(FullyQualifiedName::unquoteName).orElse(null);
      return listBefore(
          getTableName(),
          filter.getQueryParams(),
          mySqlCondition,
          postgresCondition,
          limit,
          beforeName,
          beforeId);
    }

    @Override
    default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
      String parentTeam = filter.getQueryParam("parentTeam");
      String isJoinable = filter.getQueryParam("isJoinable");
      String condition = filter.getCondition();
      if (parentTeam != null) {
        // validate parent team
        Team team = findEntityByName(parentTeam, Include.ALL);
        if (ORGANIZATION_NAME.equals(team.getName())) {
          // All the parentless teams should come under "organization" team
          condition =
              String.format(
                  "%s AND id NOT IN ( (SELECT '%s') UNION (SELECT toId FROM entity_relationship WHERE fromId!='%s' AND fromEntity='team' AND toEntity='team' AND relation=%d) )",
                  condition, team.getId(), team.getId(), Relationship.PARENT_OF.ordinal());
        } else {
          condition =
              String.format(
                  "%s AND id IN (SELECT toId FROM entity_relationship WHERE fromId='%s' AND fromEntity='team' AND toEntity='team' AND relation=%d)",
                  condition, team.getId(), Relationship.PARENT_OF.ordinal());
        }
      }
      String mySqlCondition = condition;
      String postgresCondition = condition;
      if (isJoinable != null) {
        mySqlCondition =
            String.format(
                "%s AND JSON_EXTRACT(json, '$.isJoinable') = %s ", mySqlCondition, isJoinable);
        postgresCondition =
            String.format(
                "%s AND ((json#>'{isJoinable}')::boolean)  = %s ", postgresCondition, isJoinable);
      }

      // Quoted name is stored in fullyQualifiedName column and not in the name column
      afterName = Optional.ofNullable(afterName).map(FullyQualifiedName::unquoteName).orElse(null);
      return listAfter(
          getTableName(),
          filter.getQueryParams(),
          mySqlCondition,
          postgresCondition,
          limit,
          afterName,
          afterId);
    }

    default List<String> listTeamsUnderOrganization(UUID teamId) {
      return listTeamsUnderOrganization(teamId, Relationship.PARENT_OF.ordinal());
    }

    @SqlQuery(
        "SELECT te.id "
            + "FROM team_entity te "
            + "WHERE te.id NOT IN ((SELECT :teamId) UNION "
            + "(SELECT toId FROM entity_relationship "
            + "WHERE fromId != :teamId AND fromEntity = 'team' AND relation = :relation AND toEntity = 'team'))")
    List<String> listTeamsUnderOrganization(
        @BindUUID("teamId") UUID teamId, @Bind("relation") int relation);

    default List<String> listLiveTeamsUnderOrganization(UUID teamId) {
      return listLiveTeamsUnderOrganization(teamId, Relationship.PARENT_OF.ordinal());
    }

    /**
     * Parentless teams excluding soft-deleted ones. The organization's children must honour {@code
     * deleted} like the PARENT_OF path does; filtering in SQL keeps this a single query instead of
     * resolving an EntityReference per parentless team on every request. {@code deleted} is a
     * nullable generated column, so NULL must be treated as not-deleted.
     */
    @SqlQuery(
        "SELECT te.id "
            + "FROM team_entity te "
            + "WHERE (te.deleted = FALSE OR te.deleted IS NULL) "
            + "AND te.id NOT IN ((SELECT :teamId) UNION "
            + "(SELECT toId FROM entity_relationship "
            + "WHERE fromId != :teamId AND fromEntity = 'team' AND relation = :relation AND toEntity = 'team'))")
    List<String> listLiveTeamsUnderOrganization(
        @BindUUID("teamId") UUID teamId, @Bind("relation") int relation);

    default int countLiveTeamsUnderOrganization(UUID teamId) {
      return countLiveTeamsUnderOrganization(teamId, Relationship.PARENT_OF.ordinal());
    }

    @SqlQuery(
        "SELECT COUNT(te.id) "
            + "FROM team_entity te "
            + "WHERE (te.deleted = FALSE OR te.deleted IS NULL) "
            + "AND te.id NOT IN ((SELECT :teamId) UNION "
            + "(SELECT toId FROM entity_relationship "
            + "WHERE fromId != :teamId AND fromEntity = 'team' AND relation = :relation AND toEntity = 'team'))")
    int countLiveTeamsUnderOrganization(
        @BindUUID("teamId") UUID teamId, @Bind("relation") int relation);
  }

  interface TopicDAO extends EntityDAO<Topic> {
    @Override
    default String getTableName() {
      return "topic_entity";
    }

    @Override
    default Class<Topic> getEntityClass() {
      return Topic.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  @RegisterRowMapper(UsageDetailsMapper.class)
  interface UsageDAO {
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_usage (usageDate, id, entityType, count1, count7, count30) "
                + "SELECT :date, :id, :entityType, :count1, "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= :date - "
                + "INTERVAL 6 DAY)), "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= :date - "
                + "INTERVAL 29 DAY))"
                + "ON DUPLICATE KEY UPDATE count7 = count7 - count1 + :count1, count30 = count30 - count1 + :count1, count1 = :count1",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_usage (usageDate, id, entityType, count1, count7, count30) "
                + "SELECT (:date :: date), :id, :entityType, :count1, "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= (:date :: date) - INTERVAL '6 days')), "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= (:date :: date) - INTERVAL '29 days'))"
                + "ON CONFLICT (usageDate, id) DO UPDATE SET count7 = entity_usage.count7 - entity_usage.count1 + :count1,"
                + "count30 = entity_usage.count30 - entity_usage.count1 + :count1, count1 = :count1",
        connectionType = POSTGRES)
    void insertOrReplaceCount(
        @Bind("date") String date,
        @BindUUID("id") UUID id,
        @Bind("entityType") String entityType,
        @Bind("count1") int count1);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_usage (usageDate, id, entityType, count1, count7, count30) "
                + "SELECT :date, :id, :entityType, :count1, "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= :date - "
                + "INTERVAL 6 DAY)), "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= :date - "
                + "INTERVAL 29 DAY)) "
                + "ON DUPLICATE KEY UPDATE count1 = count1 + :count1, count7 = count7 + :count1, count30 = count30 + :count1",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_usage (usageDate, id, entityType, count1, count7, count30) "
                + "SELECT (:date :: date), :id, :entityType, :count1, "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= (:date :: date) - INTERVAL '6 days')), "
                + "(:count1 + (SELECT COALESCE(SUM(count1), 0) FROM entity_usage WHERE id = :id AND usageDate >= (:date :: date) - INTERVAL '29 days')) "
                + "ON CONFLICT (usageDate, id) DO UPDATE SET count1 = entity_usage.count1 + :count1, count7 = entity_usage.count7 + :count1, count30 = entity_usage.count30 + :count1",
        connectionType = POSTGRES)
    void insertOrUpdateCount(
        @Bind("date") String date,
        @BindUUID("id") UUID id,
        @Bind("entityType") String entityType,
        @Bind("count1") int count1);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT id, usageDate, entityType, count1, count7, count30, "
                + "percentile1, percentile7, percentile30 FROM entity_usage "
                + "WHERE id = :id AND usageDate >= :date - INTERVAL :days DAY AND usageDate <= :date ORDER BY usageDate DESC",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id, usageDate, entityType, count1, count7, count30, "
                + "percentile1, percentile7, percentile30 FROM entity_usage "
                + "WHERE id = :id AND usageDate >= (:date :: date) - make_interval(days => :days) AND usageDate <= (:date :: date) ORDER BY usageDate DESC",
        connectionType = POSTGRES)
    List<UsageDetails> getUsageById(
        @BindUUID("id") UUID id, @Bind("date") String date, @Bind("days") int days);

    /** Get latest usage record */
    @SqlQuery(
        "SELECT id, usageDate, entityType, count1, count7, count30, "
            + "percentile1, percentile7, percentile30 FROM entity_usage "
            + "WHERE usageDate IN (SELECT MAX(usageDate) FROM entity_usage WHERE id = :id) AND id = :id")
    UsageDetails getLatestUsage(@Bind("id") String id);

    /** Get latest usage records for multiple entities in one query */
    @RegisterRowMapper(UsageDetailsWithIdMapper.class)
    @SqlQuery(
        "SELECT u1.id, u1.usageDate, u1.entityType, u1.count1, u1.count7, u1.count30, "
            + "u1.percentile1, u1.percentile7, u1.percentile30 FROM entity_usage u1 "
            + "INNER JOIN (SELECT id, MAX(usageDate) as maxDate FROM entity_usage WHERE id IN (<ids>) GROUP BY id) u2 "
            + "ON u1.id = u2.id AND u1.usageDate = u2.maxDate")
    List<UsageDetailsWithId> getLatestUsageBatchInternal(@BindList("ids") List<String> ids);

    default List<UsageDetailsWithId> getLatestUsageBatch(List<String> ids) {
      return EntityDAO.queryInChunks(ids, this::getLatestUsageBatchInternal);
    }

    @SqlUpdate("DELETE FROM entity_usage WHERE id = :id")
    void delete(@BindUUID("id") UUID id);

    @SqlUpdate("DELETE FROM entity_usage WHERE id IN (<ids>)")
    void deleteByIdsInternal(@BindList("ids") List<String> ids);

    /**
     * Bulk-delete usage rows for many entities in one statement per chunk instead of one statement
     * per entity. Used by the bulk hard-delete path so a service teardown does not fire one
     * {@code DELETE FROM entity_usage} round-trip per descendant table.
     */
    default void deleteByIds(List<UUID> ids) {
      if (ids == null || ids.isEmpty()) {
        return;
      }
      List<String> stringIds = ids.stream().map(UUID::toString).toList();
      int chunkSize = EntityDAO.MAX_IN_LIST_CHUNK_SIZE;
      for (int i = 0; i < stringIds.size(); i += chunkSize) {
        deleteByIdsInternal(stringIds.subList(i, Math.min(i + chunkSize, stringIds.size())));
      }
    }

    /**
     * TODO: Not sure I get what the next comment means, but tests now use mysql 8 so maybe tests can be improved here
     * Note not using in following percentile computation PERCENT_RANK function as unit tests use mysql5.7, and it does
     * not have window function
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_usage u JOIN ( "
                + "SELECT u1.id, "
                + "(SELECT COUNT(*) FROM entity_usage as u2 WHERE u2.count1 <  u1.count1 AND u2.entityType = :entityType "
                + "AND u2.usageDate = :date) as p1, "
                + "(SELECT COUNT(*) FROM entity_usage as u3 WHERE u3.count7 <  u1.count7 AND u3.entityType = :entityType "
                + "AND u3.usageDate = :date) as p7, "
                + "(SELECT COUNT(*) FROM entity_usage as u4 WHERE u4.count30 <  u1.count30 AND u4.entityType = :entityType "
                + "AND u4.usageDate = :date) as p30, "
                + "(SELECT COUNT(*) FROM entity_usage WHERE entityType = :entityType AND usageDate = :date) as total "
                + "FROM entity_usage u1 WHERE u1.entityType = :entityType AND u1.usageDate = :date"
                + ") vals ON u.id = vals.id AND usageDate = :date "
                + "SET u.percentile1 = ROUND(100 * p1/total, 2), u.percentile7 = ROUND(p7 * 100/total, 2), u.percentile30 ="
                + " ROUND(p30*100/total, 2)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_usage u "
                + "SET percentile1 = ROUND(100 * p1 / total, 2), percentile7 = ROUND(p7 * 100 / total, 2), percentile30 = ROUND(p30 * 100 / total, 2) "
                + "FROM ("
                + "   SELECT u1.id, "
                + "       (SELECT COUNT(*) FROM entity_usage as u2 WHERE u2.count1 < u1.count1 AND u2.entityType = :entityType AND u2.usageDate = (:date :: date)) as p1, "
                + "       (SELECT COUNT(*) FROM entity_usage as u3 WHERE u3.count7 < u1.count7 AND u3.entityType = :entityType AND u3.usageDate = (:date :: date)) as p7, "
                + "       (SELECT COUNT(*) FROM entity_usage as u4 WHERE u4.count30 < u1.count30 AND u4.entityType = :entityType AND u4.usageDate = (:date :: date)) as p30, "
                + "       (SELECT COUNT(*) FROM entity_usage WHERE entityType = :entityType AND usageDate = (:date :: date)"
                + "   ) as total FROM entity_usage u1 "
                + "   WHERE u1.entityType = :entityType AND u1.usageDate = (:date :: date)"
                + ") vals "
                + "WHERE u.id = vals.id AND usageDate = (:date :: date);",
        connectionType = POSTGRES)
    void computePercentile(@Bind("entityType") String entityType, @Bind("date") String date);

    class UsageDetailsMapper implements RowMapper<UsageDetails> {
      @Override
      public UsageDetails map(ResultSet r, StatementContext ctx) throws SQLException {
        UsageStats dailyStats =
            new UsageStats()
                .withCount(r.getInt("count1"))
                .withPercentileRank(r.getDouble("percentile1"));
        UsageStats weeklyStats =
            new UsageStats()
                .withCount(r.getInt("count7"))
                .withPercentileRank(r.getDouble("percentile7"));
        UsageStats monthlyStats =
            new UsageStats()
                .withCount(r.getInt("count30"))
                .withPercentileRank(r.getDouble("percentile30"));
        java.sql.Date usageDate = r.getDate("usageDate");
        return new UsageDetails()
            .withDate(usageDate != null ? usageDate.toString() : null)
            .withDailyStats(dailyStats)
            .withWeeklyStats(weeklyStats)
            .withMonthlyStats(monthlyStats);
      }
    }

    /** Usage details with entity ID for batch operations */
    class UsageDetailsWithId {
      private final String entityId;
      private final UsageDetails usageDetails;

      public UsageDetailsWithId(String entityId, UsageDetails usageDetails) {
        this.entityId = entityId;
        this.usageDetails = usageDetails;
      }

      public String getEntityId() {
        return entityId;
      }

      public UsageDetails getUsageDetails() {
        return usageDetails;
      }
    }

    class UsageDetailsWithIdMapper implements RowMapper<UsageDetailsWithId> {
      @Override
      public UsageDetailsWithId map(ResultSet r, StatementContext ctx) throws SQLException {
        String entityId = r.getString("id");
        UsageStats dailyStats =
            new UsageStats()
                .withCount(r.getInt("count1"))
                .withPercentileRank(r.getDouble("percentile1"));
        UsageStats weeklyStats =
            new UsageStats()
                .withCount(r.getInt("count7"))
                .withPercentileRank(r.getDouble("percentile7"));
        UsageStats monthlyStats =
            new UsageStats()
                .withCount(r.getInt("count30"))
                .withPercentileRank(r.getDouble("percentile30"));
        java.sql.Date usageDate = r.getDate("usageDate");
        UsageDetails usageDetails =
            new UsageDetails()
                .withDate(usageDate != null ? usageDate.toString() : null)
                .withDailyStats(dailyStats)
                .withWeeklyStats(weeklyStats)
                .withMonthlyStats(monthlyStats);
        return new UsageDetailsWithId(entityId, usageDetails);
      }
    }
  }

  interface UserDAO extends EntityDAO<User> {
    @Override
    default String getTableName() {
      return "user_entity";
    }

    @Override
    default Class<User> getEntityClass() {
      return User.class;
    }

    /**
     * Optional subtree filter set by {@code UserResource.list}: when the requested team is a
     * non-Group team, {@code teamIds} carries the ids of its whole subtree so its Users tab/export
     * include the members inherited from its sub-group descendants. Bypasses the single-team
     * {@code te.nameHash = :team} equality. The ids are server-computed UUIDs, safe to inline.
     */
    private static String subtreeTeamsCondition(String teamIdsCsv) {
      String inList =
          Arrays.stream(teamIdsCsv.split(","))
              .map(id -> "'" + id + "'")
              .collect(Collectors.joining(","));
      return " AND te.id IN (" + inList + ") ";
    }

    @Override
    default int listCount(ListFilter filter) {
      String team = EntityInterfaceUtil.quoteName(filter.getQueryParam("team"));
      String teamIdsCsv = filter.getQueryParam("teamIds");
      String isBotStr = filter.getQueryParam("isBot");
      String isAdminStr = filter.getQueryParam("isAdmin");
      String lastLoginTimeGreaterThan = filter.getQueryParam("lastLoginTimeGreaterThan");
      String lastActivityTimeGreaterThan = filter.getQueryParam("lastActivityTimeGreaterThan");
      String mySqlCondition = filter.getCondition("ue");
      String postgresCondition = filter.getCondition("ue");
      if (isAdminStr != null) {
        boolean isAdmin = Boolean.parseBoolean(isAdminStr);
        if (isAdmin) {
          mySqlCondition =
              String.format("%s AND JSON_EXTRACT(ue.json, '$.isAdmin') = TRUE ", mySqlCondition);
          postgresCondition =
              String.format("%s AND ((ue.json#>'{isAdmin}')::boolean)  = TRUE ", postgresCondition);
        } else {
          mySqlCondition =
              String.format(
                  "%s AND (JSON_EXTRACT(ue.json, '$.isAdmin') IS NULL OR JSON_EXTRACT(ue.json, '$.isAdmin') = FALSE ) ",
                  mySqlCondition);
          postgresCondition =
              String.format(
                  "%s AND (ue.json#>'{isAdmin}' IS NULL OR ((ue.json#>'{isAdmin}')::boolean) = FALSE ) ",
                  postgresCondition);
        }
      }
      if (isBotStr != null) {
        boolean isBot = Boolean.parseBoolean(isBotStr);
        if (isBot) {
          mySqlCondition = String.format("%s AND ue.isBot = TRUE ", mySqlCondition);
          postgresCondition = String.format("%s AND ue.isBot = TRUE ", postgresCondition);
        } else {
          mySqlCondition = String.format("%s AND ue.isBot = FALSE ", mySqlCondition);
          postgresCondition = String.format("%s AND ue.isBot = FALSE ", postgresCondition);
        }
      }
      if (lastLoginTimeGreaterThan != null) {
        mySqlCondition =
            String.format(
                "%s AND ue.lastLoginTime > %s ", mySqlCondition, lastLoginTimeGreaterThan);
        postgresCondition =
            String.format(
                "%s AND ue.lastLoginTime > %s ", postgresCondition, lastLoginTimeGreaterThan);
      }
      if (lastActivityTimeGreaterThan != null) {
        mySqlCondition =
            String.format(
                "%s AND ((ue.lastActivityTime IS NOT NULL AND ue.lastActivityTime > %s) OR (ue.lastLoginTime IS NOT NULL AND ue.lastLoginTime > %s)) ",
                mySqlCondition, lastActivityTimeGreaterThan, lastActivityTimeGreaterThan);
        postgresCondition =
            String.format(
                "%s AND ((ue.lastActivityTime IS NOT NULL AND ue.lastActivityTime > %s) OR (ue.lastLoginTime IS NOT NULL AND ue.lastLoginTime > %s)) ",
                postgresCondition, lastActivityTimeGreaterThan, lastActivityTimeGreaterThan);
      }
      if (teamIdsCsv != null) {
        String subtreeCondition = subtreeTeamsCondition(teamIdsCsv);
        mySqlCondition = mySqlCondition + subtreeCondition;
        postgresCondition = postgresCondition + subtreeCondition;
      }
      if (team == null
          && teamIdsCsv == null
          && isAdminStr == null
          && isBotStr == null
          && lastLoginTimeGreaterThan == null
          && lastActivityTimeGreaterThan == null) {
        return EntityDAO.super.listCount(filter);
      }
      return listCount(
          getTableName(),
          filter.getQueryParams(),
          mySqlCondition,
          postgresCondition,
          teamIdsCsv != null ? null : team,
          Relationship.HAS.ordinal());
    }

    @Override
    default List<String> listBefore(
        ListFilter filter, int limit, String beforeName, String beforeId) {
      String team = EntityInterfaceUtil.quoteName(filter.getQueryParam("team"));
      String teamIdsCsv = filter.getQueryParam("teamIds");
      String isBotStr = filter.getQueryParam("isBot");
      String isAdminStr = filter.getQueryParam("isAdmin");
      String lastLoginTimeGreaterThan = filter.getQueryParam("lastLoginTimeGreaterThan");
      String lastActivityTimeGreaterThan = filter.getQueryParam("lastActivityTimeGreaterThan");
      String mySqlCondition = filter.getCondition("ue");
      String postgresCondition = filter.getCondition("ue");
      if (isAdminStr != null) {
        boolean isAdmin = Boolean.parseBoolean(isAdminStr);
        if (isAdmin) {
          mySqlCondition =
              String.format("%s AND JSON_EXTRACT(ue.json, '$.isAdmin') = TRUE ", mySqlCondition);
          postgresCondition =
              String.format("%s AND ((ue.json#>'{isAdmin}')::boolean) = TRUE ", postgresCondition);
        } else {
          mySqlCondition =
              String.format(
                  "%s AND (JSON_EXTRACT(ue.json, '$.isAdmin') IS NULL OR JSON_EXTRACT(ue.json, '$.isAdmin') = FALSE ) ",
                  mySqlCondition);
          postgresCondition =
              String.format(
                  "%s AND (ue.json#>'{isAdmin}' IS NULL OR ((ue.json#>'{isAdmin}')::boolean) = FALSE ) ",
                  postgresCondition);
        }
      }
      if (isBotStr != null) {
        boolean isBot = Boolean.parseBoolean(isBotStr);
        if (isBot) {
          mySqlCondition = String.format("%s AND ue.isBot = TRUE ", mySqlCondition);
          postgresCondition = String.format("%s AND ue.isBot = TRUE ", postgresCondition);
        } else {
          mySqlCondition = String.format("%s AND ue.isBot = FALSE ", mySqlCondition);
          postgresCondition = String.format("%s AND ue.isBot = FALSE ", postgresCondition);
        }
      }
      if (lastLoginTimeGreaterThan != null) {
        mySqlCondition =
            String.format(
                "%s AND ue.lastLoginTime > %s ", mySqlCondition, lastLoginTimeGreaterThan);
        postgresCondition =
            String.format(
                "%s AND ue.lastLoginTime > %s ", postgresCondition, lastLoginTimeGreaterThan);
      }
      if (lastActivityTimeGreaterThan != null) {
        mySqlCondition =
            String.format(
                "%s AND ((ue.lastActivityTime IS NOT NULL AND ue.lastActivityTime > %s) OR (ue.lastLoginTime IS NOT NULL AND ue.lastLoginTime > %s)) ",
                mySqlCondition, lastActivityTimeGreaterThan, lastActivityTimeGreaterThan);
        postgresCondition =
            String.format(
                "%s AND ((ue.lastActivityTime IS NOT NULL AND ue.lastActivityTime > %s) OR (ue.lastLoginTime IS NOT NULL AND ue.lastLoginTime > %s)) ",
                postgresCondition, lastActivityTimeGreaterThan, lastActivityTimeGreaterThan);
      }
      if (teamIdsCsv != null) {
        String subtreeCondition = subtreeTeamsCondition(teamIdsCsv);
        mySqlCondition = mySqlCondition + subtreeCondition;
        postgresCondition = postgresCondition + subtreeCondition;
      }
      if (team == null
          && teamIdsCsv == null
          && isAdminStr == null
          && isBotStr == null
          && lastLoginTimeGreaterThan == null
          && lastActivityTimeGreaterThan == null) {
        return EntityDAO.super.listBefore(filter, limit, beforeName, beforeId);
      }
      return listBefore(
          getTableName(),
          filter.getQueryParams(),
          mySqlCondition,
          postgresCondition,
          teamIdsCsv != null ? null : team,
          limit,
          beforeName,
          beforeId,
          Relationship.HAS.ordinal());
    }

    @Override
    default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
      String team = EntityInterfaceUtil.quoteName(filter.getQueryParam("team"));
      String teamIdsCsv = filter.getQueryParam("teamIds");
      String isBotStr = filter.getQueryParam("isBot");
      String isAdminStr = filter.getQueryParam("isAdmin");
      String lastLoginTimeGreaterThan = filter.getQueryParam("lastLoginTimeGreaterThan");
      String lastActivityTimeGreaterThan = filter.getQueryParam("lastActivityTimeGreaterThan");
      String mySqlCondition = filter.getCondition("ue");
      String postgresCondition = filter.getCondition("ue");
      if (isAdminStr != null) {
        boolean isAdmin = Boolean.parseBoolean(isAdminStr);
        if (isAdmin) {
          mySqlCondition =
              String.format("%s AND JSON_EXTRACT(ue.json, '$.isAdmin') = TRUE ", mySqlCondition);
          postgresCondition =
              String.format("%s AND ((ue.json#>'{isAdmin}')::boolean) = TRUE ", postgresCondition);
        } else {
          mySqlCondition =
              String.format(
                  "%s AND (JSON_EXTRACT(ue.json, '$.isAdmin') IS NULL OR JSON_EXTRACT(ue.json, '$.isAdmin') = FALSE ) ",
                  mySqlCondition);
          postgresCondition =
              String.format(
                  "%s AND (ue.json#>'{isAdmin}' IS NULL OR ((ue.json#>'{isAdmin}')::boolean) = FALSE ) ",
                  postgresCondition);
        }
      }
      if (isBotStr != null) {
        boolean isBot = Boolean.parseBoolean(isBotStr);
        if (isBot) {
          mySqlCondition = String.format("%s AND ue.isBot = TRUE ", mySqlCondition);
          postgresCondition = String.format("%s AND ue.isBot = TRUE ", postgresCondition);
        } else {
          mySqlCondition = String.format("%s AND ue.isBot = FALSE ", mySqlCondition);
          postgresCondition = String.format("%s AND ue.isBot = FALSE ", postgresCondition);
        }
      }
      if (lastLoginTimeGreaterThan != null) {
        mySqlCondition =
            String.format(
                "%s AND ue.lastLoginTime > %s ", mySqlCondition, lastLoginTimeGreaterThan);
        postgresCondition =
            String.format(
                "%s AND ue.lastLoginTime > %s ", postgresCondition, lastLoginTimeGreaterThan);
      }
      if (lastActivityTimeGreaterThan != null) {
        mySqlCondition =
            String.format(
                "%s AND ((ue.lastActivityTime IS NOT NULL AND ue.lastActivityTime > %s) OR (ue.lastLoginTime IS NOT NULL AND ue.lastLoginTime > %s)) ",
                mySqlCondition, lastActivityTimeGreaterThan, lastActivityTimeGreaterThan);
        postgresCondition =
            String.format(
                "%s AND ((ue.lastActivityTime IS NOT NULL AND ue.lastActivityTime > %s) OR (ue.lastLoginTime IS NOT NULL AND ue.lastLoginTime > %s)) ",
                postgresCondition, lastActivityTimeGreaterThan, lastActivityTimeGreaterThan);
      }
      if (teamIdsCsv != null) {
        String subtreeCondition = subtreeTeamsCondition(teamIdsCsv);
        mySqlCondition = mySqlCondition + subtreeCondition;
        postgresCondition = postgresCondition + subtreeCondition;
      }
      if (team == null
          && teamIdsCsv == null
          && isAdminStr == null
          && isBotStr == null
          && lastLoginTimeGreaterThan == null
          && lastActivityTimeGreaterThan == null) {
        return EntityDAO.super.listAfter(filter, limit, afterName, afterId);
      }
      return listAfter(
          getTableName(),
          filter.getQueryParams(),
          mySqlCondition,
          postgresCondition,
          teamIdsCsv != null ? null : team,
          limit,
          afterName,
          afterId,
          Relationship.HAS.ordinal());
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT count(id) FROM ("
                + "SELECT ue.id "
                + "FROM user_entity ue "
                + "LEFT JOIN entity_relationship er on ue.id = er.toId "
                + "LEFT JOIN team_entity te on te.id = er.fromId and er.relation = :relation "
                + " <mysqlCond> "
                + " AND (:team IS NULL OR te.nameHash = :team) "
                + "GROUP BY ue.id) subquery",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT count(id) FROM ("
                + "SELECT ue.id "
                + "FROM user_entity ue "
                + "LEFT JOIN entity_relationship er on ue.id = er.toId "
                + "LEFT JOIN team_entity te on te.id = er.fromId and er.relation = :relation "
                + " <postgresCond> "
                + " AND (:team IS NULL OR te.nameHash = :team) "
                + "GROUP BY ue.id) subquery",
        connectionType = POSTGRES)
    int listCount(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("postgresCond") String postgresCond,
        @BindFQN("team") String team,
        @Bind("relation") int relation);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT ue.name, ue.id, ue.json "
                + "FROM user_entity ue "
                + "LEFT JOIN entity_relationship er on ue.id = er.toId "
                + "LEFT JOIN team_entity te on te.id = er.fromId and er.relation = :relation "
                + " <mysqlCond> "
                + "AND (:team IS NULL OR te.nameHash = :team) "
                + "AND (ue.name < :beforeName OR (ue.name = :beforeName AND ue.id < :beforeId)) "
                + "GROUP BY ue.name, ue.id, ue.json "
                + "ORDER BY ue.name DESC,ue.id DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY name,id",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT ue.name, ue.id, ue.json "
                + "FROM user_entity ue "
                + "LEFT JOIN entity_relationship er on ue.id = er.toId "
                + "LEFT JOIN team_entity te on te.id = er.fromId and er.relation = :relation "
                + " <postgresCond> "
                + "AND (:team IS NULL OR te.nameHash = :team) "
                + "AND (ue.name < :beforeName OR (ue.name = :beforeName AND ue.id < :beforeId))  "
                + "GROUP BY ue.name, ue.id, ue.json "
                + "ORDER BY ue.name DESC,ue.id DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY name,id",
        connectionType = POSTGRES)
    List<String> listBefore(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("postgresCond") String postgresCond,
        @BindFQN("team") String team,
        @Bind("limit") int limit,
        @Bind("beforeName") String beforeName,
        @Bind("beforeId") String beforeId,
        @Bind("relation") int relation);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT ue.json "
                + "FROM user_entity ue "
                + "LEFT JOIN entity_relationship er on ue.id = er.toId "
                + "LEFT JOIN team_entity te on te.id = er.fromId and er.relation = :relation "
                + " <mysqlCond> "
                + "AND (:team IS NULL OR te.nameHash = :team) "
                + "AND (ue.name > :afterName OR (ue.name = :afterName AND ue.id > :afterId)) "
                + "GROUP BY ue.name, ue.id, ue.json "
                + "ORDER BY ue.name,ue.id "
                + "LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT ue.json "
                + "FROM user_entity ue "
                + "LEFT JOIN entity_relationship er on ue.id = er.toId "
                + "LEFT JOIN team_entity te on te.id = er.fromId and er.relation = :relation "
                + " <postgresCond> "
                + "AND (:team IS NULL OR te.nameHash = :team) "
                + "AND (ue.name > :afterName OR (ue.name = :afterName AND ue.id > :afterId))  "
                + "GROUP BY ue.name,ue.id, ue.json "
                + "ORDER BY ue.name,ue.id "
                + "LIMIT :limit",
        connectionType = POSTGRES)
    List<String> listAfter(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("postgresCond") String postgresCond,
        @BindFQN("team") String team,
        @Bind("limit") int limit,
        @Bind("afterName") String afterName,
        @Bind("afterId") String afterId,
        @Bind("relation") int relation);

    // Bare equality on MySQL: its collation is already case-insensitive and indexed. Postgres is
    // case-sensitive, so LOWER(), backed by idx_user_entity_{email,name}_lower.
    @ConnectionAwareSqlQuery(
        value = "SELECT COUNT(*) FROM user_entity WHERE email = :email",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT COUNT(*) FROM user_entity WHERE LOWER(email) = LOWER(:email)",
        connectionType = POSTGRES)
    int checkEmailExists(@Bind("email") String email);

    @ConnectionAwareSqlQuery(
        value = "SELECT COUNT(*) FROM user_entity WHERE name = :name",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT COUNT(*) FROM user_entity WHERE LOWER(name) = LOWER(:name)",
        connectionType = POSTGRES)
    int checkUserNameExists(@Bind("name") String name);

    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM user_entity WHERE name = :name AND email = :email",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM user_entity WHERE LOWER(name) = LOWER(:name) AND LOWER(email) = LOWER(:email)",
        connectionType = POSTGRES)
    String findUserByNameAndEmail(@Bind("name") String name, @Bind("email") String email);

    // At most one row: emails are stored lowercased (normalized on write since 1.5.0, which also
    // de-duplicated existing rows by LOWER(email)) and user_entity has a UNIQUE constraint on it.
    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM user_entity WHERE email = :email",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM user_entity WHERE LOWER(email) = LOWER(:email)",
        connectionType = POSTGRES)
    String findUserByEmail(@Bind("email") String email);

    record NameEmail(String name, String email) {}

    class NameEmailMapper implements RowMapper<NameEmail> {
      @Override
      public NameEmail map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new NameEmail(rs.getString("name"), rs.getString("email"));
      }
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT name, email FROM user_entity WHERE email LIKE :domainSuffix AND deleted = FALSE "
                + "AND (isBot IS NULL OR isBot = FALSE) "
                + "AND name > :afterName ORDER BY name LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT name, email FROM user_entity WHERE LOWER(email) LIKE LOWER(:domainSuffix) AND deleted = FALSE "
                + "AND (isBot IS NULL OR isBot = FALSE) "
                + "AND name > :afterName ORDER BY name LIMIT :limit",
        connectionType = POSTGRES)
    @RegisterRowMapper(NameEmailMapper.class)
    List<NameEmail> listUsersWithEmailDomain(
        @Bind("domainSuffix") String domainSuffix,
        @Bind("afterName") String afterName,
        @Bind("limit") int limit);

    @Override
    default User findEntityByName(String fqn, Include include) {
      return EntityDAO.super.findEntityByName(fqn.toLowerCase(), include);
    }

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE user_entity SET json = JSON_SET(json, '$.lastActivityTime', :lastActivityTime) WHERE nameHash = :nameHash AND deleted = false",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE user_entity SET json = jsonb_set(json, '{lastActivityTime}', to_jsonb(:lastActivityTime::bigint)) WHERE nameHash = :nameHash AND deleted = false",
        connectionType = POSTGRES)
    void updateLastActivityTime(
        @BindFQN("nameHash") String nameHash, @Bind("lastActivityTime") long lastActivityTime);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE user_entity SET json = JSON_SET(json, '$.lastLoginTime', :lastLoginTime) WHERE nameHash = :nameHash AND deleted = false",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE user_entity SET json = jsonb_set(json, '{lastLoginTime}', to_jsonb(:lastLoginTime::bigint)) WHERE nameHash = :nameHash AND deleted = false",
        connectionType = POSTGRES)
    void updateLastLoginTime(
        @BindFQN("nameHash") String nameHash, @Bind("lastLoginTime") long lastLoginTime);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE user_entity SET json = JSON_SET(json, '$.lastActivityTime', "
                + "CASE nameHash "
                + "<caseStatements> "
                + "END) "
                + "WHERE nameHash IN (<nameHashes>) AND deleted = false",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE user_entity SET json = jsonb_set(json, '{lastActivityTime}', "
                + "CASE nameHash "
                + "<caseStatements> "
                + "END::text::jsonb) "
                + "WHERE nameHash IN (<nameHashes>) AND deleted = false",
        connectionType = POSTGRES)
    void updateLastActivityTimeBulk(
        @Define("caseStatements") String caseStatements,
        @BindList("nameHashes") List<String> nameHashes);

    @SqlQuery(
        "SELECT lastActivityTime FROM user_entity "
            + "WHERE isBot = FALSE AND lastActivityTime IS NOT NULL AND deleted = FALSE "
            + "ORDER BY lastActivityTime DESC LIMIT 1")
    Long getMaxLastActivityTime();

    @SqlQuery(
        "SELECT COUNT(DISTINCT id) FROM user_entity "
            + "WHERE isBot = false "
            + "AND deleted = false "
            + "AND lastActivityTime >= :since")
    int countDailyActiveUsers(@Bind("since") long since);
  }

  interface ChangeEventDAO {
    /**
     * One page of the change events after {@code offset}, newest first: at most {@code limit}
     * events and {@link #MAX_BYTES_PER_READ} bytes of them, and always the first, so a page can
     * hold fewer events than asked and the next one starts after those it holds.
     */
    default List<String> listUnprocessedEvents(long offset, int limit, int paginationOffset) {
      List<Long> offsets =
          offsetsWithinBudget(
              listUnprocessedSizes(offset, limit, paginationOffset), MAX_BYTES_PER_READ);
      return offsets.isEmpty() ? List.of() : inPageOrder(offsets, listByOffsets(offsets));
    }

    // An event deleted between the two reads is left out of the page.
    private static List<String> inPageOrder(List<Long> offsets, List<ChangeEventRecord> rows) {
      Map<Long, String> jsonByOffset = new HashMap<>();
      rows.forEach(row -> jsonByOffset.put(row.offset(), row.json()));
      return offsets.stream().map(jsonByOffset::get).filter(Objects::nonNull).toList();
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT `offset`, LENGTH(json) AS bytes FROM change_event WHERE `offset` > :offset "
                + "ORDER BY eventTime DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT \"offset\", octet_length(json::text) AS bytes FROM change_event "
                + "WHERE \"offset\" > :offset "
                + "ORDER BY eventTime DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = POSTGRES)
    @RegisterRowMapper(ChangeEventSizeMapper.class)
    List<ChangeEventSize> listUnprocessedSizes(
        @Bind("offset") long offset,
        @Bind("limit") int limit,
        @Bind("paginationOffset") int paginationOffset);

    // The listings below answer each event without the entity it carries: the alert pages read
    // only the event's own fields, and the entity is as large as the asset that changed.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT JSON_REMOVE(json, '$.changeEvent.entity') AS json, source FROM consumers_dlq "
                + "WHERE id = :id ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json #- '{changeEvent,entity}' AS json, source FROM consumers_dlq "
                + "WHERE id = :id ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = POSTGRES)
    @RegisterRowMapper(FailedEventResponseMapper.class)
    List<FailedEventResponse> listFailedEventsById(
        @Bind("id") String id,
        @Bind("limit") int limit,
        @Bind("paginationOffset") int paginationOffset);

    @SqlQuery("SELECT COUNT(*) FROM consumers_dlq WHERE id = :id")
    long countFailedEvents(@Bind("id") String id);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT JSON_REMOVE(json, '$.changeEvent.entity') AS json, source FROM consumers_dlq "
                + "WHERE id = :id AND source = :source "
                + "ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json #- '{changeEvent,entity}' AS json, source FROM consumers_dlq "
                + "WHERE id = :id AND source = :source "
                + "ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = POSTGRES)
    @RegisterRowMapper(FailedEventResponseMapper.class)
    List<FailedEventResponse> listFailedEventsByIdAndSource(
        @Bind("id") String id,
        @Bind("source") String source,
        @Bind("limit") int limit,
        @Bind("paginationOffset") int paginationOffset);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT JSON_REMOVE(json, '$.changeEvent.entity') AS json, source FROM consumers_dlq "
                + "ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json #- '{changeEvent,entity}' AS json, source FROM consumers_dlq "
                + "ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = POSTGRES)
    @RegisterRowMapper(FailedEventResponseMapper.class)
    List<FailedEventResponse> listAllFailedEvents(
        @Bind("limit") int limit, @Bind("paginationOffset") int paginationOffset);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT JSON_REMOVE(json, '$.changeEvent.entity') AS json, source FROM consumers_dlq "
                + "WHERE source = :source "
                + "ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json #- '{changeEvent,entity}' AS json, source FROM consumers_dlq "
                + "WHERE source = :source "
                + "ORDER BY timestamp DESC LIMIT :limit OFFSET :paginationOffset",
        connectionType = POSTGRES)
    @RegisterRowMapper(FailedEventResponseMapper.class)
    List<FailedEventResponse> listAllFailedEventsBySource(
        @Bind("source") String source,
        @Bind("limit") int limit,
        @Bind("paginationOffset") int paginationOffset);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json, status, timestamp "
                + "FROM ( "
                + "    SELECT JSON_REMOVE(json, '$.changeEvent.entity') AS json, "
                + "      'FAILED' AS status, timestamp "
                + "    FROM consumers_dlq WHERE id = :id "
                + "    UNION ALL "
                + "    SELECT JSON_REMOVE(json, '$.entity') AS json, 'SUCCESSFUL' AS status, timestamp "
                + "    FROM successful_sent_change_events WHERE event_subscription_id = :id "
                + ") AS combined_events "
                + "ORDER BY timestamp DESC "
                + "LIMIT :limit OFFSET :paginationOffset",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json, status, timestamp "
                + "FROM ( "
                + "    SELECT json #- '{changeEvent,entity}' AS json, 'failed' AS status, timestamp "
                + "    FROM consumers_dlq WHERE id = :id "
                + "    UNION ALL "
                + "    SELECT json - 'entity' AS json, 'successful' AS status, timestamp "
                + "    FROM successful_sent_change_events WHERE event_subscription_id = :id "
                + ") AS combined_events "
                + "ORDER BY timestamp DESC "
                + "LIMIT :limit OFFSET :paginationOffset",
        connectionType = POSTGRES)
    @RegisterRowMapper(EventResponseMapper.class)
    List<TypedEvent> listAllEventsWithStatuses(
        @Bind("id") String id,
        @Bind("limit") int limit,
        @Bind("paginationOffset") long paginationOffset);

    @SqlQuery("SELECT json FROM change_event ce where ce.offset > :offset")
    List<String> listUnprocessedEvents(@Bind("offset") long offset);

    @SqlQuery(
        "SELECT CASE WHEN EXISTS (SELECT 1 FROM event_subscription_entity WHERE id = :id) THEN 1 ELSE 0 END AS record_exists")
    int recordExists(@Bind("id") String id);

    /**
     * Every change event is written through here, so none is stored with a masked field
     * (ADR:2026-10-26-masked-fields-stay-out-of-change-events-and-version-history). Inside a unit
     * of work the event is written when the unit is about to commit
     * (ADR:2026-12-24-a-unit-of-work-writes-its-change-events-last).
     */
    default void insert(String json) {
      String masked = ChangeEventMasking.masked(json);
      UnitOfWork.current()
          .ifPresentOrElse(
              unit -> unit.writeEventsLast(List.of(masked)), () -> insertMaskedRow(masked));
    }

    default void insertBatch(List<String> jsons) {
      if (nullOrEmpty(jsons)) {
        return;
      }
      List<String> masked = jsons.stream().map(ChangeEventMasking::masked).toList();
      UnitOfWork.current()
          .ifPresentOrElse(unit -> unit.writeEventsLast(masked), () -> insertMaskedRows(masked));
    }

    /** Only for {@link #insert}: the event must already be masked. */
    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO change_event (json) VALUES (:json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO change_event (json) VALUES (:json :: jsonb)",
        connectionType = POSTGRES)
    void insertMaskedRow(@BindJson("json") String json);

    /** Only for {@link #insertBatch} and {@link UnitOfWork}: the events must already be masked. */
    @Transaction
    @ConnectionAwareSqlBatch(
        value = "INSERT INTO change_event (json) VALUES (:json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlBatch(
        value = "INSERT INTO change_event (json) VALUES (CAST(:json AS jsonb))",
        connectionType = POSTGRES)
    void insertMaskedRows(@BindJson("json") List<String> jsons);

    @SqlUpdate("DELETE FROM change_event WHERE entityType = :entityType")
    void deleteAll(@Bind("entityType") String entityType);

    default List<ChangeEventRecord> listAfter(
        EventType eventType,
        List<String> entityTypes,
        long timestamp,
        long endTs,
        long afterOffset,
        int limit) {
      List<ChangeEventRecord> result;
      if (nullOrEmpty(entityTypes)) {
        result = Collections.emptyList();
      } else if (entityTypes.getFirst().equals("*")) {
        result =
            listAfterWithoutEntityFilter(eventType.value(), timestamp, endTs, afterOffset, limit);
      } else {
        result =
            listAfterWithEntityFilter(
                eventType.value(), entityTypes, timestamp, endTs, afterOffset, limit);
      }
      return result;
    }

    // Deferred join: sort/limit on `offset` only, fetch json by PK — keeps the json blob out of
    // MySQL's filesort (else ER_OUT_OF_SORTMEMORY on wide rows). Caller re-sorts; no outer ORDER
    // BY.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT c.`offset` AS offset, c.json AS json FROM change_event c INNER JOIN ("
                + "SELECT `offset` FROM change_event WHERE eventType = :eventType "
                + "AND entityType IN (<entityTypes>) AND eventTime >= :timestamp AND eventTime <= :endTs "
                + "AND `offset` > :afterOffset ORDER BY `offset` ASC LIMIT :limit) k "
                + "ON c.`offset` = k.`offset`",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT c.\"offset\" AS offset, c.json AS json FROM change_event c INNER JOIN ("
                + "SELECT \"offset\" FROM change_event WHERE eventType = :eventType "
                + "AND entityType IN (<entityTypes>) AND eventTime >= :timestamp AND eventTime <= :endTs "
                + "AND \"offset\" > :afterOffset ORDER BY \"offset\" ASC LIMIT :limit) k "
                + "ON c.\"offset\" = k.\"offset\"",
        connectionType = POSTGRES)
    @RegisterRowMapper(ChangeEventRecordMapper.class)
    List<ChangeEventRecord> listAfterWithEntityFilter(
        @Bind("eventType") String eventType,
        @BindList("entityTypes") List<String> entityTypes,
        @Bind("timestamp") long timestamp,
        @Bind("endTs") long endTs,
        @Bind("afterOffset") long afterOffset,
        @Bind("limit") int limit);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT c.`offset` AS offset, c.json AS json FROM change_event c INNER JOIN ("
                + "SELECT `offset` FROM change_event WHERE eventType = :eventType "
                + "AND eventTime >= :timestamp AND eventTime <= :endTs AND `offset` > :afterOffset "
                + "ORDER BY `offset` ASC LIMIT :limit) k ON c.`offset` = k.`offset`",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT c.\"offset\" AS offset, c.json AS json FROM change_event c INNER JOIN ("
                + "SELECT \"offset\" FROM change_event WHERE eventType = :eventType "
                + "AND eventTime >= :timestamp AND eventTime <= :endTs AND \"offset\" > :afterOffset "
                + "ORDER BY \"offset\" ASC LIMIT :limit) k ON c.\"offset\" = k.\"offset\"",
        connectionType = POSTGRES)
    @RegisterRowMapper(ChangeEventRecordMapper.class)
    List<ChangeEventRecord> listAfterWithoutEntityFilter(
        @Bind("eventType") String eventType,
        @Bind("timestamp") long timestamp,
        @Bind("endTs") long endTs,
        @Bind("afterOffset") long afterOffset,
        @Bind("limit") int limit);

    @SqlQuery(
        "SELECT json FROM change_event ce  WHERE ce.offset > :offset ORDER BY ce.offset ASC LIMIT :limit")
    List<String> list(@Bind("limit") long limit, @Bind("offset") long offset);

    @ConnectionAwareSqlQuery(value = "SELECT MAX(offset) FROM change_event", connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT MAX(\"offset\") FROM change_event",
        connectionType = POSTGRES)
    long getLatestOffset();

    @SqlQuery("SELECT count(*) FROM change_event")
    long listCount();

    /** Record holding change event offset and JSON for cursor-based pagination. */
    record ChangeEventRecord(long offset, String json) {}

    /** How many bytes a change event's stored JSON takes, read without loading the JSON. */
    record ChangeEventSize(long offset, long bytes) {}

    /** The most change events one read returns, whatever the caller asks for. */
    int MAX_ROWS_PER_READ = 1000;

    /** The most bytes of change event JSON one read loads, except that it always loads one. */
    long MAX_BYTES_PER_READ = 8L * 1024 * 1024;

    /**
     * Returns the change events after {@code afterOffset} in offset order, with their offsets for
     * cursor tracking. A read stops at {@link #MAX_ROWS_PER_READ} events and at {@link
     * #MAX_BYTES_PER_READ} bytes, because each event embeds a whole entity: the events it leaves
     * out are the first ones the next read returns, so a short read does not mean the caller has
     * caught up (ADR:2026-10-26-alerting-bounds-the-work-of-each-request-and-tick).
     */
    default List<ChangeEventRecord> listWithOffset(long limit, long afterOffset) {
      int rows = Math.clamp(limit, 1, MAX_ROWS_PER_READ);
      List<Long> offsets =
          offsetsWithinBudget(listSizesAfter(rows, afterOffset), MAX_BYTES_PER_READ);
      return offsets.isEmpty() ? List.of() : listByOffsets(offsets);
    }

    /**
     * The offsets of the leading events whose sizes add up to at most {@code maxBytes}, and always
     * the first one: a prefix, so the events left out are the next ones in order.
     */
    static List<Long> offsetsWithinBudget(List<ChangeEventSize> sizes, long maxBytes) {
      List<Long> offsets = new ArrayList<>();
      long bytes = 0;
      for (ChangeEventSize size : sizes) {
        bytes += size.bytes();
        if (!offsets.isEmpty() && bytes > maxBytes) {
          break;
        }
        offsets.add(size.offset());
      }
      return List.copyOf(offsets);
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT `offset`, LENGTH(json) AS bytes FROM change_event "
                + "WHERE `offset` > :afterOffset ORDER BY `offset` ASC LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT \"offset\", octet_length(json::text) AS bytes FROM change_event "
                + "WHERE \"offset\" > :afterOffset ORDER BY \"offset\" ASC LIMIT :limit",
        connectionType = POSTGRES)
    @RegisterRowMapper(ChangeEventSizeMapper.class)
    List<ChangeEventSize> listSizesAfter(
        @Bind("limit") int limit, @Bind("afterOffset") long afterOffset);

    // An event deleted between the two reads is missing here, which the reader treats as a gap.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT `offset`, json FROM change_event WHERE `offset` IN (<offsets>) "
                + "ORDER BY `offset` ASC",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT \"offset\", json FROM change_event WHERE \"offset\" IN (<offsets>) "
                + "ORDER BY \"offset\" ASC",
        connectionType = POSTGRES)
    @RegisterRowMapper(ChangeEventRecordMapper.class)
    List<ChangeEventRecord> listByOffsets(@BindList("offsets") List<Long> offsets);
  }

  class ChangeEventSizeMapper implements RowMapper<ChangeEventDAO.ChangeEventSize> {
    @Override
    public ChangeEventDAO.ChangeEventSize map(ResultSet rs, StatementContext ctx)
        throws SQLException {
      return new ChangeEventDAO.ChangeEventSize(rs.getLong("offset"), rs.getLong("bytes"));
    }
  }

  class ChangeEventRecordMapper implements RowMapper<ChangeEventDAO.ChangeEventRecord> {
    @Override
    public ChangeEventDAO.ChangeEventRecord map(ResultSet rs, StatementContext ctx)
        throws SQLException {
      return new ChangeEventDAO.ChangeEventRecord(rs.getLong("offset"), rs.getString("json"));
    }
  }

  class FailedEventResponseMapper implements RowMapper<FailedEventResponse> {
    @Override
    public FailedEventResponse map(ResultSet rs, StatementContext ctx) throws SQLException {
      FailedEventResponse response = new FailedEventResponse();
      response.setSource(rs.getString("source"));
      FailedEvent failedEvent =
          ChangeEventJsonUtils.readOrNull(rs.getString("json"), FailedEvent.class);
      if (failedEvent != null) {
        response.setFailingSubscriptionId(failedEvent.getFailingSubscriptionId());
        response.setChangeEvent(failedEvent.getChangeEvent());
        response.setReason(failedEvent.getReason());
        response.setTimestamp(failedEvent.getTimestamp());
      }
      return response;
    }
  }

  class EventResponseMapper implements RowMapper<TypedEvent> {
    @Override
    public TypedEvent map(ResultSet rs, StatementContext ctx) throws SQLException {
      TypedEvent response = new TypedEvent();
      String status = rs.getString("status").toLowerCase();
      boolean isFailed = TypedEvent.Status.FAILED.value().equalsIgnoreCase(status);

      // An unreadable payload still yields a row: the status and timestamp columns say an event
      // happened, and one stale payload must not fail the whole page.
      Object event =
          isFailed
              ? ChangeEventJsonUtils.readOrNull(rs.getString("json"), FailedEvent.class)
              : ChangeEventJsonUtils.readOrNull(rs.getString("json"), ChangeEvent.class);
      response.setData(event == null ? List.of() : List.of(event));
      response.setStatus(isFailed ? TypedEvent.Status.FAILED : TypedEvent.Status.fromValue(status));

      long timestampMillis = rs.getLong("timestamp");
      response.setTimestamp((double) timestampMillis);
      return response;
    }
  }

  interface TypeEntityDAO extends EntityDAO<Type> {
    @Override
    default String getTableName() {
      return "type_entity";
    }

    @Override
    default Class<Type> getEntityClass() {
      return Type.class;
    }

    @Override
    default boolean supportsSoftDelete() {
      return false;
    }
  }

  interface UserPreferencesDAO {
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO user_preferences (userId, json, updatedAt) VALUES (:userId, :json, :updatedAt) "
                + "ON DUPLICATE KEY UPDATE json = :json, updatedAt = :updatedAt",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO user_preferences (userId, json, updatedAt) VALUES (:userId, (:json :: jsonb), :updatedAt) "
                + "ON CONFLICT (userId) DO UPDATE SET json = (:json :: jsonb), updatedAt = :updatedAt",
        connectionType = POSTGRES)
    void upsert(
        @BindUUID("userId") UUID userId,
        @Bind("json") String json,
        @Bind("updatedAt") long updatedAt);

    @SqlQuery("SELECT json FROM user_preferences WHERE userId = :userId")
    String findByUserId(@BindUUID("userId") UUID userId);

    @SqlUpdate("DELETE FROM user_preferences WHERE userId = :userId")
    void deleteByUserId(@BindUUID("userId") UUID userId);
  }
}
