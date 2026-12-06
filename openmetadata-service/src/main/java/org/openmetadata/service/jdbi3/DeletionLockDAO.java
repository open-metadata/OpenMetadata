package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindBean;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.jdbi.BindUUID;

/**
 * DAO for managing entity deletion locks to prevent concurrent modifications
 * during cascade deletion operations.
 */
@RegisterRowMapper(DeletionLockMapper.class)
public interface DeletionLockDAO {

  default void insert(DeletionLock lock) {
    insertRow(lock, lock.getId(), lock.getEntityId());
  }

  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO entity_deletion_lock (id, entityId, entityType, entityFqn, lockType, "
              + "lockedBy, lockedAt, expectedCompletion, deletionScope, metadata) "
              + "VALUES (:id, :entityId, :lock.entityType, :lock.entityFqn, :lock.lockType, "
              + ":lock.lockedBy, :lock.lockedAt, :lock.expectedCompletion, :lock.deletionScope, :lock.metadata)",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "INSERT INTO entity_deletion_lock (id, entityId, entityType, entityFqn, lockType, "
              + "lockedBy, lockedAt, expectedCompletion, deletionScope, metadata) "
              + "VALUES (CAST(:id AS UUID), CAST(:entityId AS UUID), :lock.entityType, :lock.entityFqn, :lock.lockType, "
              + ":lock.lockedBy, :lock.lockedAt, :lock.expectedCompletion, :lock.deletionScope, :lock.metadata)",
      connectionType = POSTGRES)
  void insertRow(
      @BindBean("lock") DeletionLock lock,
      @BindUUID("id") UUID id,
      @BindUUID("entityId") UUID entityId);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT * FROM entity_deletion_lock WHERE entityId = :entityId AND entityType = :entityType",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT * FROM entity_deletion_lock WHERE entityId = CAST(:entityId AS UUID) AND entityType = :entityType",
      connectionType = POSTGRES)
  DeletionLock findByEntity(
      @BindUUID("entityId") UUID entityId, @Bind("entityType") String entityType);

  @ConnectionAwareSqlQuery(
      value = "SELECT * FROM entity_deletion_lock WHERE entityFqn LIKE CONCAT(:fqnPrefix, '%')",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT * FROM entity_deletion_lock WHERE entityFqn LIKE :fqnPrefix || '%'",
      connectionType = POSTGRES)
  List<DeletionLock> findByFqnPrefix(@Bind("fqnPrefix") String fqnPrefix);

  @ConnectionAwareSqlQuery(
      value =
          "SELECT * FROM entity_deletion_lock WHERE "
              + "entityFqn = :fqn OR "
              + ":fqn LIKE CONCAT(entityFqn, '.%')",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT * FROM entity_deletion_lock WHERE "
              + "entityFqn = :fqn OR "
              + ":fqn LIKE entityFqn || '.%'",
      connectionType = POSTGRES)
  List<DeletionLock> findParentLocks(@Bind("fqn") String fqn);

  @SqlQuery("SELECT * FROM entity_deletion_lock WHERE lockedAt < :staleTime")
  List<DeletionLock> findStaleLocks(@Bind("staleTime") Instant staleTime);

  @ConnectionAwareSqlUpdate(
      value = "DELETE FROM entity_deletion_lock WHERE id = :id",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value = "DELETE FROM entity_deletion_lock WHERE id = CAST(:id AS UUID)",
      connectionType = POSTGRES)
  void delete(@BindUUID("id") UUID id);

  @ConnectionAwareSqlUpdate(
      value =
          "DELETE FROM entity_deletion_lock WHERE entityId = :entityId AND entityType = :entityType",
      connectionType = MYSQL)
  @ConnectionAwareSqlUpdate(
      value =
          "DELETE FROM entity_deletion_lock WHERE entityId = CAST(:entityId AS UUID) AND entityType = :entityType",
      connectionType = POSTGRES)
  void deleteByEntity(@BindUUID("entityId") UUID entityId, @Bind("entityType") String entityType);

  @SqlUpdate("DELETE FROM entity_deletion_lock WHERE lockedAt < :staleTime")
  int deleteStaleLocks(@Bind("staleTime") Instant staleTime);

  @SqlQuery("SELECT COUNT(*) FROM entity_deletion_lock")
  int countActiveLocks();

  @SqlQuery("SELECT COUNT(*) FROM entity_deletion_lock WHERE entityType = :entityType")
  int countActiveLocksByType(@Bind("entityType") String entityType);
}
