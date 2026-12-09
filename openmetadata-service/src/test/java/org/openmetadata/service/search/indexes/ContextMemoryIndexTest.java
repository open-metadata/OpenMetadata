/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryScope;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.ContextMemoryType;
import org.openmetadata.schema.entity.context.MemoryOutcomes;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemorySharedPrincipal;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;

class ContextMemoryIndexTest {
  @Test
  void anOrdinaryMemoryRewritePreservesExistingVectorFields() {
    Map<String, Object> doc = new HashMap<>();
    ContextMemoryIndex.VECTOR_FIELDS.forEach(field -> doc.put(field, "current-vector-value"));

    new ContextMemoryIndex(baseMemory()).buildSearchIndexDocInternal(doc);

    for (String field : ContextMemoryIndex.VECTOR_FIELDS) {
      assertEquals("current-vector-value", doc.get(field), field);
    }
    assertTrue(
        SearchClient.FIELDS_TO_REMOVE_WHEN_NULL.containsAll(ContextMemoryIndex.VECTOR_FIELDS));
  }

  private static MockedStatic<Entity> entityStaticMock;

  @BeforeAll
  static void setUp() {
    SearchRepository mockSearchRepo =
        Mockito.mock(SearchRepository.class, Mockito.RETURNS_DEEP_STUBS);
    entityStaticMock = Mockito.mockStatic(Entity.class);
    entityStaticMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepo);
  }

  @AfterAll
  static void tearDown() {
    entityStaticMock.close();
  }

  @Test
  void buildSearchIndexDoc_populatesMemorySpecificFields() {
    ContextMemory memory =
        baseMemory()
            .withTitle("Find certified tables")
            .withSummary("Quick guide on Certification filtering")
            .withMemoryType(ContextMemoryType.FAQ)
            .withMemoryScope(ContextMemoryScope.USER_GLOBAL)
            .withEntityStatus(ContextMemoryStatus.APPROVED)
            .withPinned(true)
            .withSourceType(ContextMemorySourceType.CHAT_PROMOTION)
            .withUsageCount(7)
            .withLastUsedAt(1_700_000_000_000L);

    ContextMemoryIndex index = new ContextMemoryIndex(memory);
    Map<String, Object> doc = index.buildSearchIndexDocInternal(new HashMap<>());

    assertEquals("Find certified tables", doc.get("title"));
    assertEquals("Quick guide on Certification filtering", doc.get("summary"));
    assertEquals("How do I find certified tables?", doc.get("question"));
    assertEquals("Filter the Explore page by the Certification tag.", doc.get("answer"));
    assertEquals(ContextMemoryType.FAQ.value(), doc.get("memoryType"));
    assertEquals(ContextMemoryScope.USER_GLOBAL.value(), doc.get("memoryScope"));
    assertFalse(
        doc.containsKey("status"),
        "the memory's stage is indexed through the shared entityStatus field, not its own status");
    assertEquals(true, doc.get("pinned"));
    assertEquals(ContextMemorySourceType.CHAT_PROMOTION.value(), doc.get("sourceType"));
    assertEquals(7, doc.get("usageCount"));
    assertEquals(1_700_000_000_000L, doc.get("lastUsedAt"));
  }

  @Test
  void buildSearchIndexDoc_nullPinnedDefaultsToFalse() {
    Map<String, Object> doc =
        new ContextMemoryIndex(baseMemory()).buildSearchIndexDocInternal(new HashMap<>());

    assertEquals(false, doc.get("pinned"));
  }

  @Test
  void buildSearchIndexDoc_convertsSourceUuidsToStrings() {
    UUID conversationId = UUID.randomUUID();
    UUID humanMessageId = UUID.randomUUID();
    UUID assistantMessageId = UUID.randomUUID();
    ContextMemory memory =
        baseMemory()
            .withSourceConversation(conversationId)
            .withSourceHumanMessage(humanMessageId)
            .withSourceAssistantMessage(assistantMessageId);

    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(new HashMap<>());

    assertEquals(conversationId.toString(), doc.get("sourceConversation"));
    assertEquals(humanMessageId.toString(), doc.get("sourceHumanMessage"));
    assertEquals(assistantMessageId.toString(), doc.get("sourceAssistantMessage"));
  }

  @Test
  void buildSearchIndexDoc_nullSourceFieldsResolveToNull() {
    Map<String, Object> doc =
        new ContextMemoryIndex(baseMemory()).buildSearchIndexDocInternal(new HashMap<>());

    assertNull(doc.get("sourceConversation"));
    assertNull(doc.get("sourceHumanMessage"));
    assertNull(doc.get("sourceAssistantMessage"));
  }

  /**
   * A write carries a memory's source as its source entity alone, so the index names that file as
   * the source a filter can read; an article is no file.
   */
  @Test
  void buildSearchIndexDoc_namesTheFileAWriteCarriesAsItsSource() {
    EntityReference file =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.CONTEXT_FILE)
            .withName("Published handbook");
    entityStaticMock
        .when(() -> Entity.getEntity(file, "", Include.NON_DELETED))
        .thenReturn(new ContextFile().withId(file.getId()));
    EntityReference page = new EntityReference().withId(UUID.randomUUID()).withType(Entity.PAGE);

    Map<String, Object> fromFile =
        new ContextMemoryIndex(baseMemory().withSourceEntity(file))
            .buildSearchIndexDocInternal(new HashMap<>());
    Map<String, Object> fromPage =
        new ContextMemoryIndex(baseMemory().withSourceEntity(page))
            .buildSearchIndexDocInternal(new HashMap<>());

    assertNotNull(fromFile.get("sourceFile"));
    assertEquals(file.getId(), ((EntityReference) fromFile.get("sourceFile")).getId());
    assertEquals(
        "Published handbook", ((EntityReference) fromFile.get("sourceFile")).getDisplayName());
    assertNull(fromPage.get("sourceFile"), "an article is no file");
  }

  @Test
  void buildSearchIndexDoc_nullUsageCountDefaultsToZero() {
    ContextMemory memory = baseMemory().withUsageCount(null);
    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(new HashMap<>());

    assertEquals(0, doc.get("usageCount"));
  }

  @Test
  void aPrivateDocumentIsIndexedByIdRatherThanName() {
    EntityReference file =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.CONTEXT_FILE)
            .withName("Private handbook")
            .withFullyQualifiedName("Private handbook")
            .withDisplayName("Private handbook");
    entityStaticMock
        .when(() -> Entity.getEntity(file, "", Include.NON_DELETED))
        .thenReturn(
            new ContextFile()
                .withId(file.getId())
                .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE)));
    ContextMemory memory =
        baseMemory()
            .withPrimaryEntity(file)
            .withSourceEntity(file)
            .withSourceFile(file)
            .withRelatedEntities(List.of(file));

    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(JsonUtils.getMap(memory));

    String indexed = JsonUtils.pojoToJson(doc);
    assertFalse(indexed.contains("Private handbook"), indexed);
    assertEquals(file.getId().toString(), doc.get(ContextMemoryIndex.FIELD_ANCHOR_ID));
    assertEquals(file.getId(), ((EntityReference) doc.get("sourceFile")).getId());
    assertEquals("Private handbook", memory.getSourceFile().getName());
  }

  @Test
  void aDeletedDocumentKeepsItsAnchorIdWithoutAnActiveReference() {
    EntityReference page =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.PAGE)
            .withName("Deleted article")
            .withDeleted(true);
    ContextMemory memory = baseMemory().withPrimaryEntity(page);

    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(new HashMap<>());

    assertEquals(page.getId().toString(), doc.get(ContextMemoryIndex.FIELD_ANCHOR_ID));
    EntityReference anchor = (EntityReference) doc.get("primaryEntity");
    assertEquals(page.getId(), anchor.getId());
    assertEquals(Entity.PAGE, anchor.getType());
    assertTrue(anchor.getDeleted());
    assertNull(anchor.getName());
  }

  @Test
  void buildSearchIndexDoc_aMemoryNeverCountedIndexesNoOutcomes() {
    ContextMemory memory = baseMemory().withUsageCount(37);
    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(JsonUtils.getMap(memory));

    assertFalse(
        doc.containsKey("outcomes"),
        "a list read from search must fall back to usage, not show zero citations");
    assertEquals(37, doc.get("usageCount"));
  }

  @Test
  void buildSearchIndexDoc_indexesTheStoredOutcomes() {
    ContextMemory memory =
        baseMemory()
            .withOutcomes(
                new MemoryOutcomes()
                    .withAppliedCount(12)
                    .withPositiveCount(3)
                    .withNegativeCount(1)
                    .withCorrectedCount(2)
                    .withLastAppliedAt(1_700_000_000_000L)
                    .withLastCorrectedAt(1_690_000_000_000L)
                    .withCountedAt(1_700_000_500_000L));
    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(JsonUtils.getMap(memory));

    Map<?, ?> outcomes = (Map<?, ?>) doc.get("outcomes");
    assertEquals(12, outcomes.get("appliedCount"));
    assertEquals(3, outcomes.get("positiveCount"));
    assertEquals(1, outcomes.get("negativeCount"));
    assertEquals(2, outcomes.get("correctedCount"));
    assertEquals(1_700_000_000_000L, outcomes.get("lastAppliedAt"));
    assertEquals(1_690_000_000_000L, outcomes.get("lastCorrectedAt"));
    assertEquals(1_700_000_500_000L, outcomes.get("countedAt"));
  }

  @Test
  void buildSearchIndexDoc_flattensShareConfig() {
    UUID userId = UUID.randomUUID();
    EntityReference principal = new EntityReference().withId(userId).withType(Entity.USER);
    MemoryShareConfig shareConfig =
        new MemoryShareConfig()
            .withVisibility(MemoryVisibility.SHARED)
            .withSharedWith(List.of(new MemorySharedPrincipal().withPrincipal(principal)));
    ContextMemory memory = baseMemory().withShareConfig(shareConfig);

    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(new HashMap<>());

    assertEquals(MemoryVisibility.SHARED.value(), doc.get("visibility"));
    @SuppressWarnings("unchecked")
    List<String> sharedWithIds = (List<String>) doc.get("sharedWithIds");
    assertEquals(List.of(userId.toString()), sharedWithIds);
  }

  @Test
  void buildSearchIndexDoc_nullEntriesInSharedWithAreSkippedNotThrown() {
    UUID userId = UUID.randomUUID();
    EntityReference principal = new EntityReference().withId(userId).withType(Entity.USER);
    List<MemorySharedPrincipal> sharedWith = new ArrayList<>();
    sharedWith.add(null);
    sharedWith.add(new MemorySharedPrincipal());
    sharedWith.add(new MemorySharedPrincipal().withPrincipal(new EntityReference()));
    sharedWith.add(new MemorySharedPrincipal().withPrincipal(principal));
    MemoryShareConfig shareConfig =
        new MemoryShareConfig().withVisibility(MemoryVisibility.SHARED).withSharedWith(sharedWith);
    ContextMemory memory = baseMemory().withShareConfig(shareConfig);

    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(new HashMap<>());

    @SuppressWarnings("unchecked")
    List<String> sharedWithIds = (List<String>) doc.get("sharedWithIds");
    assertEquals(List.of(userId.toString()), sharedWithIds);
  }

  @Test
  void buildSearchIndexDoc_nullShareConfigYieldsEmptySharedWith() {
    Map<String, Object> doc =
        new ContextMemoryIndex(baseMemory()).buildSearchIndexDocInternal(new HashMap<>());

    assertNull(doc.get("visibility"));
    assertEquals(ContextMemoryIndex.UNANCHORED, doc.get(ContextMemoryIndex.FIELD_ANCHOR_ID));
    @SuppressWarnings("unchecked")
    List<String> sharedWithIds = (List<String>) doc.get("sharedWithIds");
    assertTrue(sharedWithIds.isEmpty());
  }

  @Test
  void buildSearchIndexDoc_populatesEntityReferencesWithDisplayName() {
    EntityReference primaryEntity =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE).withName("orders");
    EntityReference relatedEntity =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.TABLE)
            .withName("customers")
            .withDisplayName("Customers Dim");
    EntityReference rootMemory =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.CONTEXT_MEMORY)
            .withName("root-mem");
    EntityReference parentMemory =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.CONTEXT_MEMORY)
            .withName("parent-mem")
            .withDisplayName("Parent Memory");

    ContextMemory memory =
        baseMemory()
            .withPrimaryEntity(primaryEntity)
            .withRelatedEntities(List.of(relatedEntity))
            .withRootMemory(rootMemory)
            .withParentMemory(parentMemory);

    Map<String, Object> doc =
        new ContextMemoryIndex(memory).buildSearchIndexDocInternal(new HashMap<>());

    EntityReference docPrimary = (EntityReference) doc.get("primaryEntity");
    assertNotNull(docPrimary);
    assertEquals("orders", docPrimary.getDisplayName());
    assertEquals(primaryEntity.getId().toString(), doc.get(ContextMemoryIndex.FIELD_ANCHOR_ID));

    @SuppressWarnings("unchecked")
    List<EntityReference> docRelated = (List<EntityReference>) doc.get("relatedEntities");
    assertEquals(1, docRelated.size());
    assertEquals("Customers Dim", docRelated.get(0).getDisplayName());

    EntityReference docRoot = (EntityReference) doc.get("rootMemory");
    assertEquals("root-mem", docRoot.getDisplayName());

    EntityReference docParent = (EntityReference) doc.get("parentMemory");
    assertEquals("Parent Memory", docParent.getDisplayName());
  }

  @Test
  void buildSearchIndexDoc_nullEntityReferencesAreSafe() {
    Map<String, Object> doc =
        new ContextMemoryIndex(baseMemory()).buildSearchIndexDocInternal(new HashMap<>());

    assertNull(doc.get("primaryEntity"));
    assertNull(doc.get("rootMemory"));
    assertNull(doc.get("parentMemory"));
    @SuppressWarnings("unchecked")
    List<EntityReference> related = (List<EntityReference>) doc.get("relatedEntities");
    assertTrue(related.isEmpty());
  }

  @Test
  void entityTypeName_matchesContextMemoryConstant() {
    assertEquals(Entity.CONTEXT_MEMORY, new ContextMemoryIndex(baseMemory()).getEntityTypeName());
  }

  @Test
  void requiredReindexFields_includeTagsFromTaggableIndex() {
    ContextMemoryIndex index = new ContextMemoryIndex(baseMemory());

    assertTrue(index.getRequiredReindexFields().contains("tags"));
    assertTrue(index.getRequiredReindexFields().contains("owners"));
  }

  @Test
  void requiredReindexFields_includeTheRelationshipFieldsTheDocReads() {
    Set<String> fields = new ContextMemoryIndex(baseMemory()).getRequiredReindexFields();

    assertTrue(fields.containsAll(Set.of("primaryEntity", "relatedEntities", "sourceFile")));
  }

  private ContextMemory baseMemory() {
    return new ContextMemory()
        .withId(UUID.randomUUID())
        .withName("test-memory")
        .withFullyQualifiedName("test-memory")
        .withQuestion("How do I find certified tables?")
        .withAnswer("Filter the Explore page by the Certification tag.");
  }
}
