package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.type.Include;

class InheritanceParentCacheTest {

  private static final UUID SCHEMA_ID = UUID.randomUUID();

  private final AtomicInteger loads = new AtomicInteger();

  private DatabaseSchema load() {
    loads.incrementAndGet();
    return new DatabaseSchema().withId(SCHEMA_ID).withName("schema").withDescription("parent");
  }

  private Object read(Supplier<DatabaseSchema> loader) {
    return InheritanceParentCache.read(
        "databaseSchema", SCHEMA_ID, "owners,tags", Include.ALL, DatabaseSchema.class, loader);
  }

  @Test
  void outsideABatchEveryReadLoads() {
    read(this::load);
    read(this::load);

    assertEquals(2, loads.get());
  }

  @Test
  void insideABatchAParentIsLoadedOnceAndEachReaderGetsItsOwnCopy() {
    try (InheritanceParentCache.Batch batch = InheritanceParentCache.open()) {
      Object first = batch.call(() -> read(this::load));
      Object second = batch.call(() -> read(this::load));

      assertEquals(1, loads.get());
      assertEquals(first, second);
      assertNotSame(first, second);
    }
  }

  @Test
  void aWriteOfTheParentMakesTheNextReadLoadItAgain() {
    try (InheritanceParentCache.Batch batch = InheritanceParentCache.open()) {
      batch.call(() -> read(this::load));
      InheritanceParentCache.invalidate("databaseSchema", SCHEMA_ID);
      batch.call(() -> read(this::load));

      assertEquals(2, loads.get());
    }
  }

  @Test
  void aParentWrittenWhileItLoadsIsNotKept() {
    try (InheritanceParentCache.Batch batch = InheritanceParentCache.open()) {
      batch.call(
          () ->
              read(
                  () -> {
                    DatabaseSchema schema = load();
                    InheritanceParentCache.invalidate("databaseSchema", SCHEMA_ID);
                    return schema;
                  }));
      batch.call(() -> read(this::load));

      assertEquals(2, loads.get());
    }
  }

  @Test
  void aClosedBatchNoLongerAnswersReads() {
    InheritanceParentCache.Batch batch = InheritanceParentCache.open();
    batch.call(() -> read(this::load));
    batch.close();

    batch.call(() -> read(this::load));

    assertEquals(2, loads.get());
  }

  @Test
  void aWriteOfAnAncestorEvictsTheParentsThatInheritedFromIt() {
    UUID databaseId = UUID.randomUUID();
    try (InheritanceParentCache.Batch batch = InheritanceParentCache.open()) {
      Supplier<DatabaseSchema> schemaReadingItsDatabase =
          () -> {
            InheritanceParentCache.read(
                "database", databaseId, "owners", Include.ALL, DatabaseSchema.class, this::load);
            return load();
          };
      batch.call(() -> read(schemaReadingItsDatabase));
      InheritanceParentCache.invalidate("database", databaseId);
      batch.call(() -> read(this::load));

      assertEquals(3, loads.get());
    }
  }

  @Test
  void aParentIsReadAgainOnceItIsOlderThanTheMaximumAge() {
    AtomicLong now = new AtomicLong(1_000);
    try (InheritanceParentCache.Batch batch = InheritanceParentCache.open(now::get)) {
      batch.call(() -> read(this::load));
      now.addAndGet(InheritanceParentCache.MAX_AGE_MILLIS - 1);
      batch.call(() -> read(this::load));
      now.addAndGet(1);
      batch.call(() -> read(this::load));

      assertEquals(2, loads.get());
    }
  }
}
