package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AiGovernanceDAOs.AISkillDAO;
import org.openmetadata.service.jdbi3.EntityDAO.PermissionKey;
import org.openmetadata.service.jdbi3.EntityDAO.PermissionScan;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.security.listaccess.RowPredicate.ExactDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerUnderTeams;
import org.openmetadata.service.security.listaccess.ValueSource.Inherited;
import org.openmetadata.service.security.listaccess.ValueSource.Own;
import org.openmetadata.service.security.listaccess.ValueSource.Self;
import org.openmetadata.service.util.FullyQualifiedName;

/** Registry tables can be created years after the relationship table, under a different collation. */
class RowFilterMixedCollationIT {
  private static final String MODERN = "utf8mb4_0900_ai_ci";
  private static final String LEGACY = "utf8mb4_unicode_ci";
  private static final String TABLE = "ai_registry_skill_entity";
  private static final RowStorage SKILL =
      new RowStorage(Entity.AI_SKILL, TABLE, "fqnHash", new Own(), new Own(), new Own(), true);
  private static final RowStorage SERVICE =
      new RowStorage(
          Entity.LLM_SERVICE,
          "llm_service_entity",
          "nameHash",
          new Own(),
          new Own(),
          new Own(),
          true);
  private static final RowStorage MODEL =
      new RowStorage(
          Entity.LLM_MODEL,
          "llm_model_entity",
          "fqnHash",
          new Own(),
          new Inherited(SERVICE, 1),
          new Own(),
          true);
  private static final UUID OWNER = new UUID(0, 10);
  private static final UUID TEAM = new UUID(0, 11);
  private static final UUID DOMAIN = new UUID(0, 12);
  private static final String FIRST = new UUID(0, 1).toString();
  private static final String DENIED = new UUID(0, 2).toString();
  private static final String LAST = new UUID(0, 3).toString();
  private static final PermissionKey START = new PermissionKey("", "", false);

  @Test
  void countAndPermissionScanUseTheSameReadableKeys() {
    ScratchDatabase.withDatabase(
        handle -> {
          createCatalog(handle);
          insertSkills(handle);
          final var dao = handle.attach(AISkillDAO.class);
          assertReadableKeys(dao, new OwnedBy(Set.of(OWNER)));
          assertReadableKeys(dao, new OwnerUnderTeams(Set.of(TEAM)));
          assertReadableKeys(dao, new ExactDomains(Set.of("Finance")));
          final RowStorage users =
              new RowStorage(
                  Entity.USER, "user_entity", "nameHash", new Self(), new Own(), new Own(), false);
          assertEquals(
              List.of(OWNER.toString()),
              matchingIds(handle, users, new OwnerUnderTeams(Set.of(TEAM))));
        });
  }

  @Test
  void inheritedDomainLooksUpItsServiceByHashAcrossCollations() {
    ScratchDatabase.withDatabase(
        handle -> {
          createCatalog(handle);
          insertDomain(handle);
          handle.execute(
              "CREATE TABLE llm_service_entity (id VARCHAR(36) PRIMARY KEY, nameHash VARCHAR(32) UNIQUE)"
                  + collation(LEGACY));
          handle.execute(
              "CREATE TABLE llm_model_entity (id VARCHAR(36) PRIMARY KEY, fqnHash VARCHAR(65))"
                  + collation(MODERN));
          handle.execute(
              "INSERT INTO llm_service_entity VALUES (?, ?)",
              LAST,
              FullyQualifiedName.buildHash("permitted"));
          handle.execute(
              "INSERT INTO llm_model_entity VALUES (?, ?), (?, ?)",
              FIRST,
              FullyQualifiedName.buildHash("permitted.model"),
              DENIED,
              FullyQualifiedName.buildHash("other.model"));
          addRelation(handle, DOMAIN, LAST, Entity.DOMAIN, Entity.LLM_SERVICE, Relationship.HAS);
          assertEquals(
              List.of(FIRST), matchingIds(handle, MODEL, new ExactDomains(Set.of("Finance"))));
        });
  }

  private static List<String> matchingIds(
      Handle handle, RowStorage storage, RowPredicate predicate) {
    final String condition = new SqlRowFilterRenderer().render(predicate, storage, storage.table());
    return handle
        .createQuery("SELECT id FROM " + storage.table() + " WHERE " + condition)
        .mapTo(String.class)
        .list();
  }

  private static void assertReadableKeys(AISkillDAO dao, RowPredicate predicate) {
    final String where = "WHERE " + new SqlRowFilterRenderer().render(predicate, SKILL, TABLE);
    assertEquals(2, dao.listCount(TABLE, "fqnHash", Map.of(), where));
    assertEquals(
        List.of(new PermissionKey("same", FIRST, false), new PermissionKey("same", LAST, true)),
        dao.listPermissionKeys(
            TABLE, where, Map.of(), new PermissionScan("same", FIRST, false, 5), START));
    assertEquals(
        List.of(new PermissionKey("same", FIRST, true), new PermissionKey("same", LAST, false)),
        dao.listPermissionKeys(
            TABLE, where, Map.of(), new PermissionScan("same", LAST, true, 5), START));
  }

  private static void createCatalog(Handle handle) {
    final String modern = collation(MODERN);
    final String legacy = collation(LEGACY);
    handle.execute(
        "CREATE TABLE " + TABLE + " (id VARCHAR(36) PRIMARY KEY, name VARCHAR(64))" + modern);
    handle.execute(
        "CREATE TABLE user_entity (id VARCHAR(36) PRIMARY KEY, deleted BOOLEAN)" + modern);
    handle.execute(
        "CREATE TABLE team_entity (id VARCHAR(36) PRIMARY KEY, deleted BOOLEAN)" + modern);
    handle.execute(
        "CREATE TABLE domain_entity (id VARCHAR(36) PRIMARY KEY, fqnHash VARCHAR(64))" + modern);
    handle.execute(
        "CREATE TABLE entity_relationship (fromId VARCHAR(36), toId VARCHAR(36), fromEntity VARCHAR(64), "
            + "toEntity VARCHAR(64), relation INT, deleted BOOLEAN)"
            + legacy);
  }

  private static void insertSkills(Handle handle) {
    insertDomain(handle);
    handle.execute(
        "INSERT INTO " + TABLE + " VALUES (?, 'same'), (?, 'same'), (?, 'same')",
        FIRST,
        DENIED,
        LAST);
    handle.execute(
        "INSERT INTO user_entity VALUES (?, FALSE), (?, FALSE)", OWNER.toString(), DENIED);
    addRelation(handle, TEAM, OWNER.toString(), Entity.TEAM, Entity.USER, Relationship.HAS);
    for (String skill : List.of(FIRST, LAST)) {
      addRelation(handle, OWNER, skill, Entity.USER, Entity.AI_SKILL, Relationship.OWNS);
      addRelation(handle, DOMAIN, skill, Entity.DOMAIN, Entity.AI_SKILL, Relationship.HAS);
    }
  }

  private static void insertDomain(Handle handle) {
    handle.execute(
        "INSERT INTO domain_entity VALUES (?, ?)",
        DOMAIN.toString(),
        FullyQualifiedName.buildHash("Finance"));
  }

  private static String collation(String name) {
    return ScratchDatabase.dialect() == ConnectionType.MYSQL
        ? " DEFAULT CHARSET=utf8mb4 COLLATE=" + name
        : "";
  }

  private static void addRelation(
      Handle handle, UUID from, String to, String fromType, String toType, Relationship kind) {
    handle.execute(
        "INSERT INTO entity_relationship VALUES (?, ?, ?, ?, ?, FALSE)",
        from.toString(),
        to,
        fromType,
        toType,
        kind.ordinal());
  }
}
