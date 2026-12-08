package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageProcessingStatus;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;

/**
 * The conditional writes a page or context file processor makes, through the server's own
 * repositories on the live database of the lane's dialect. Each row has a unique name and is
 * hard-deleted afterwards.
 */
class ContextProcessingConditionalWriteSqlIT {
  @Test
  void fileProcessingPreservesConsolidatedEdits() {
    UUID fileId = UUID.randomUUID();
    UUID pageId = UUID.randomUUID();
    try {
      assertFileWrites(fileId);
      assertPageWrites(pageId);
    } finally {
      hardDelete(Entity.getCollectionDAO().contextFileDAO(), fileId);
      hardDelete(Entity.getCollectionDAO().knowledgePageDAO(), pageId);
    }
  }

  // Deletes the row if a check stored it; a check that failed first may have stored nothing.
  private static void hardDelete(EntityDAO<?> dao, UUID id) {
    dao.delete(dao.getTableName(), id);
  }

  private void assertPageWrites(UUID id) {
    KnowledgePageRepository repository =
        (KnowledgePageRepository) Entity.getEntityRepository(Entity.PAGE);
    String name = "page_" + id;
    Page snapshot =
        new Page()
            .withId(id)
            .withName(name)
            .withFullyQualifiedName(name)
            .withPageType(PageType.ARTICLE)
            .withPage(new Article())
            .withVersion(0.2)
            .withUpdatedAt(100L)
            .withUpdatedBy(Entity.ADMIN_USER_NAME)
            .withDescription("Original body");
    repository.storeEntity(snapshot, false);
    Page edited =
        JsonUtils.deepCopy(snapshot, Page.class)
            .withUpdatedAt(101L)
            .withDescription("Current body");
    repository.storeEntity(edited, true);
    Page result =
        JsonUtils.deepCopy(snapshot, Page.class)
            .withVersion(0.3)
            .withUpdatedAt(102L)
            .withProcessingStatus(PageProcessingStatus.Processed);

    assertThrows(
        PreconditionFailedException.class,
        () -> repository.storeEntityWithVersion(result, true, 0.2, 100L));
    assertEquals(edited.getDescription(), readPage(snapshot.getId()).getDescription());

    Page refreshed =
        JsonUtils.deepCopy(edited, Page.class)
            .withVersion(0.3)
            .withUpdatedAt(102L)
            .withProcessingStatus(PageProcessingStatus.Processed);
    EntityReference parent = new EntityReference().withId(UUID.randomUUID()).withType(Entity.PAGE);
    refreshed.setParent(parent);
    repository.storeEntityWithVersion(refreshed, true, 0.2, 101L);
    assertEquals(parent, refreshed.getParent());
    refreshed.setParent(null);
    assertEquals(
        JsonUtils.valueToTree(refreshed), JsonUtils.valueToTree(readPage(snapshot.getId())));

    Page legacy = JsonUtils.deepCopy(refreshed, Page.class).withVersion(0.4).withUpdatedAt(103L);
    repository.storeEntityWithVersion(legacy, true, 0.3, null);
    assertEquals(JsonUtils.valueToTree(legacy), JsonUtils.valueToTree(readPage(snapshot.getId())));
  }

  private Page readPage(UUID id) {
    return Entity.getCollectionDAO().knowledgePageDAO().findEntityById(id);
  }

  private void assertFileWrites(UUID id) {
    ContextFileRepository repository =
        (ContextFileRepository) Entity.getEntityRepository(Entity.CONTEXT_FILE);
    String name = "report_" + id;
    ContextFile snapshot =
        new ContextFile()
            .withId(id)
            .withName(name)
            .withFullyQualifiedName(name)
            .withVersion(0.2)
            .withUpdatedAt(100L)
            .withUpdatedBy(Entity.ADMIN_USER_NAME)
            .withProcessingStatus(ProcessingStatus.Analyzing);
    repository.storeEntity(snapshot, false);
    ContextFile edited =
        JsonUtils.deepCopy(snapshot, ContextFile.class)
            .withUpdatedAt(101L)
            .withDescription("Updated description")
            .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
    repository.storeEntity(edited, true);
    ContextFile result =
        JsonUtils.deepCopy(snapshot, ContextFile.class)
            .withVersion(0.3)
            .withUpdatedAt(102L)
            .withProcessingStatus(ProcessingStatus.Processed)
            .withExtractedText("Extracted text");

    assertThrows(
        PreconditionFailedException.class,
        () -> repository.storeEntityWithVersion(result, true, 0.2, 100L));
    assertEquals(edited, readFile(snapshot.getId()));

    ContextFile refreshed = JsonUtils.deepCopy(edited, ContextFile.class);
    refreshed.setProcessingStatus(result.getProcessingStatus());
    refreshed.setExtractedText(result.getExtractedText());
    refreshed.setVersion(result.getVersion());
    refreshed.setUpdatedAt(result.getUpdatedAt());
    repository.storeEntityWithVersion(refreshed, true, 0.2, 101L);
    assertEquals(refreshed, readFile(snapshot.getId()));

    assertThrows(
        PreconditionFailedException.class,
        () -> repository.storeEntityWithVersion(result, true, 0.2, 102L));

    ContextFile legacy =
        JsonUtils.deepCopy(refreshed, ContextFile.class).withVersion(0.4).withUpdatedAt(103L);
    repository.storeEntityWithVersion(legacy, true, 0.3, null);
    assertEquals(legacy, readFile(snapshot.getId()));
  }

  private ContextFile readFile(UUID id) {
    return Entity.getCollectionDAO().contextFileDAO().findEntityById(id);
  }
}
