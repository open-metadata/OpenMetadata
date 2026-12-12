package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.FeedDAOs.TaskDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

class TaskAboutFqnCollationIT {
  @Test
  void repointsOnlyTasksAboutTheRenamedGlossaryAndItsTerms() {
    assumeTrue(ScratchDatabase.dialect() == ConnectionType.MYSQL);
    ScratchDatabase.withDatabase(
        handle -> {
          createMixedCollationTables(handle);
          final UUID glossary = addTask(handle, "abc", Entity.GLOSSARY);
          final UUID term = addTask(handle, "abc.def", Entity.GLOSSARY_TERM);
          final UUID prompt = addTask(handle, "abc", Entity.PROMPT_TEMPLATE);
          final UUID otherTerm = addTask(handle, "abcd.def", Entity.GLOSSARY_TERM);

          final int changed =
              handle
                  .attach(TaskDAO.class)
                  .repointAboutFqnHash(
                      "abc",
                      "fed",
                      Entity.GLOSSARY,
                      Relationship.MENTIONED_IN.ordinal(),
                      List.of(Entity.GLOSSARY_TERM));

          assertEquals(2, changed);
          assertEquals("fed", aboutHash(handle, glossary));
          assertEquals("fed.def", aboutHash(handle, term));
          assertEquals("abc", aboutHash(handle, prompt));
          assertEquals("abcd.def", aboutHash(handle, otherTerm));
        });
  }

  private static void createMixedCollationTables(Handle handle) {
    handle.execute(
        """
        CREATE TABLE task_entity (id VARCHAR(36) PRIMARY KEY, json JSON NOT NULL,
          aboutFqnHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin
            GENERATED ALWAYS AS (json ->> '$.aboutFqnHash') STORED, INDEX (aboutFqnHash))
        DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
        """);
    handle.execute(
        """
        CREATE TABLE entity_relationship (toId VARCHAR(36), toEntity VARCHAR(256),
          relation TINYINT, fromEntity VARCHAR(256), INDEX (toId, toEntity, relation))
        DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
        """);
  }

  private static UUID addTask(Handle handle, String hash, String entityType) {
    final UUID id = UUID.randomUUID();
    handle.execute(
        "INSERT INTO task_entity (id, json) VALUES (?, JSON_OBJECT('aboutFqnHash', ?))",
        id.toString(),
        hash);
    handle.execute(
        "INSERT INTO entity_relationship (toId, toEntity, relation, fromEntity) VALUES (?, 'task', ?, ?)",
        id.toString(),
        Relationship.MENTIONED_IN.ordinal(),
        entityType);
    return id;
  }

  private static String aboutHash(Handle handle, UUID id) {
    return handle
        .select("SELECT aboutFqnHash FROM task_entity WHERE id = ?", id.toString())
        .mapTo(String.class)
        .one();
  }
}
