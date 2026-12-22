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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemorySharedPrincipal;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.context.center.MemorySourceDisclosure;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;

public class ContextMemoryIndex implements TaggableIndex {

  public static final String FIELD_STATUS = "entityStatus";
  public static final String FIELD_ANCHOR_ID = "anchorId";
  public static final String FIELD_MEMORY_SCOPE = "memoryScope";
  public static final String FIELD_MEMORY_TYPE = "memoryType";
  public static final String FIELD_PINNED = "pinned";
  public static final String FIELD_OUTCOMES = "outcomes";
  public static final String UNANCHORED = "unanchored";

  /** What a similar-memory lookup ranks on, and the share of the text's terms a hit must hold. */
  public static final List<String> SIMILARITY_FIELDS =
      List.of("question", "answer", "title", "summary");

  public static final String SIMILARITY_MINIMUM_SHOULD_MATCH = "30%";

  /** A hit names its memory by id, or a chunk by the memory it belongs to. */
  public static final String FIELD_ID = "id";

  public static final String FIELD_PARENT_ID = "parentId";

  /** All a similar-memory lookup reads of a hit, so an embedding a document carries stays behind. */
  public static final List<String> SIMILARITY_RESULT_FIELDS = List.of(FIELD_ID, FIELD_PARENT_ID);

  /** The file a memory shows as its source; an article source is not indexed. */
  public static final String FIELD_SOURCE_FILE_ID = "sourceFile.id";

  public static final Set<String> VECTOR_FIELDS =
      Set.of(
          "embedding",
          "textToEmbed",
          "textToLLMContext",
          "fingerprint",
          "parentId",
          "chunkIndex",
          "chunkCount");

  private static final Set<String> REINDEX_RELATIONSHIP_FIELDS =
      Set.of(
          ContextMemoryRepository.FIELD_PRIMARY_ENTITY,
          ContextMemoryRepository.FIELD_RELATED_ENTITIES,
          ContextMemoryRepository.FIELD_SOURCE_ENTITY,
          ContextMemoryRepository.FIELD_SOURCE_FILE);

  final ContextMemory memory;

  public ContextMemoryIndex(ContextMemory memory) {
    this.memory = memory;
  }

  @Override
  public Object getEntity() {
    return memory;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.CONTEXT_MEMORY;
  }

  @Override
  public Set<String> getRequiredReindexFields() {
    Set<String> fields = new HashSet<>(TaggableIndex.super.getRequiredReindexFields());
    fields.addAll(REINDEX_RELATIONSHIP_FIELDS);
    return Set.copyOf(fields);
  }

  @Override
  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    doc.put("title", memory.getTitle());
    doc.put("summary", memory.getSummary());
    doc.put("question", memory.getQuestion());
    doc.put("answer", memory.getAnswer());
    doc.put(FIELD_MEMORY_TYPE, memoryTypeValue(memory));
    doc.put(FIELD_MEMORY_SCOPE, memoryScopeValue(memory));
    doc.put(FIELD_PINNED, Boolean.TRUE.equals(memory.getPinned()));
    doc.put("sourceType", memory.getSourceType() != null ? memory.getSourceType().value() : null);
    doc.put(
        "sourceConversation",
        memory.getSourceConversation() != null ? memory.getSourceConversation().toString() : null);
    doc.put(
        "sourceHumanMessage",
        memory.getSourceHumanMessage() != null ? memory.getSourceHumanMessage().toString() : null);
    doc.put(
        "sourceAssistantMessage",
        memory.getSourceAssistantMessage() != null
            ? memory.getSourceAssistantMessage().toString()
            : null);
    doc.put("usageCount", memory.getUsageCount() != null ? memory.getUsageCount() : 0);
    doc.put("lastUsedAt", memory.getLastUsedAt());
    applyOutcomes(doc);

    applyShareConfig(doc);
    applyEntityReferences(doc);
    return doc;
  }

  /**
   * Only a counted memory indexes outcomes: a list read from search then shows an uncounted one's
   * usage, not zero citations, and a sort on a count puts it last.
   */
  private void applyOutcomes(Map<String, Object> doc) {
    if (memory.getOutcomes() != null) {
      doc.put(FIELD_OUTCOMES, JsonUtils.getMap(memory.getOutcomes()));
    }
  }

  public static String memoryTypeValue(ContextMemory memory) {
    return memory.getMemoryType() == null ? null : memory.getMemoryType().value();
  }

  public static String memoryScopeValue(ContextMemory memory) {
    return memory.getMemoryScope() == null ? null : memory.getMemoryScope().value();
  }

  public static String statusValue(ContextMemory memory) {
    return memory.getEntityStatus() == null ? null : memory.getEntityStatus().value();
  }

  private void applyShareConfig(Map<String, Object> doc) {
    doc.putAll(shareConfigFields(memory));
  }

  /**
   * The share-config fields the search-time privacy filter matches on, as indexed. Exposed as a
   * static so the vector chunk documents ({@link
   * org.openmetadata.service.search.vector.VectorDocBuilder}) stamp byte-identical values to the
   * entity document: {@link
   * org.openmetadata.service.search.security.ContextMemorySearchVisibility} is applied to both, so
   * any divergence between them is a privacy bug rather than a cosmetic inconsistency.
   */
  public static Map<String, Object> shareConfigFields(ContextMemory memory) {
    Map<String, Object> fields = shareConfigFields(memory.getShareConfig());
    fields.put(FIELD_ANCHOR_ID, anchorId(memory));
    return fields;
  }

  /**
   * The share fields for any entity governed by a {@link MemoryShareConfig}. Context files carry the
   * same config and are filtered by the same query, so they stamp through here rather than through a
   * second copy that could drift.
   */
  public static Map<String, Object> shareConfigFields(MemoryShareConfig shareConfig) {
    MemoryVisibility visibility = shareConfig == null ? null : shareConfig.getVisibility();
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("visibility", visibility == null ? null : visibility.value());
    fields.put("sharedWithIds", sharedWithIds(shareConfig));
    return fields;
  }

  public static String anchorId(ContextMemory memory) {
    EntityReference anchor = memory.getPrimaryEntity();
    // Context files and pages remain anchors: search cannot evaluate their read rules per hit.
    return anchor == null
        ? UNANCHORED
        : anchor.getId() == null ? "anchored" : anchor.getId().toString();
  }

  private static List<String> sharedWithIds(MemoryShareConfig shareConfig) {
    List<String> sharedWithIds = new ArrayList<>();
    List<MemorySharedPrincipal> sharedWith =
        shareConfig == null ? List.of() : listOrEmpty(shareConfig.getSharedWith());
    for (MemorySharedPrincipal principal : sharedWith) {
      if (principal != null
          && principal.getPrincipal() != null
          && principal.getPrincipal().getId() != null) {
        sharedWithIds.add(principal.getPrincipal().getId().toString());
      }
    }
    return sharedWithIds;
  }

  private void applyEntityReferences(Map<String, Object> doc) {
    Map<UUID, Boolean> publicFiles = new HashMap<>();
    doc.put("primaryEntity", indexPrimaryEntity(publicFiles));
    doc.put(
        "relatedEntities",
        listOrEmpty(memory.getRelatedEntities()).stream()
            .map(reference -> indexReference(reference, publicFiles))
            .toList());
    doc.put("rootMemory", getEntityWithDisplayName(memory.getRootMemory()));
    doc.put("parentMemory", getEntityWithDisplayName(memory.getParentMemory()));
    doc.put("sourceEntity", indexReference(memory.getSourceEntity(), publicFiles));
    doc.put("sourceFile", indexReference(sourceFileOf(memory), publicFiles));
  }

  private EntityReference indexPrimaryEntity(Map<UUID, Boolean> publicFiles) {
    final EntityReference anchor = memory.getPrimaryEntity();
    return anchor != null && Boolean.TRUE.equals(anchor.getDeleted())
        ? new EntityReference().withId(anchor.getId()).withType(anchor.getType()).withDeleted(true)
        : indexReference(anchor, publicFiles);
  }

  /** A memory's search audience can include people who cannot read its source file. */
  private EntityReference indexReference(
      EntityReference reference, Map<UUID, Boolean> publicFiles) {
    if (reference != null
        && Entity.CONTEXT_FILE.equals(reference.getType())
        && !publicFiles.computeIfAbsent(
            reference.getId(), id -> MemorySourceDisclosure.everyoneMayRead(reference))) {
      return new EntityReference().withId(reference.getId()).withType(reference.getType());
    }
    return getEntityWithDisplayName(reference);
  }

  /** A write carries the memory's source as its source entity; a reindex reads the file view. */
  private static EntityReference sourceFileOf(ContextMemory memory) {
    EntityReference source =
        memory.getSourceFile() != null ? memory.getSourceFile() : memory.getSourceEntity();
    return source != null && Entity.CONTEXT_FILE.equals(source.getType()) ? source : null;
  }

  public static Map<String, Float> getFields() {
    Map<String, Float> fields = SearchIndex.getDefaultFields();
    fields.put("question", 10.0f);
    fields.put("question.ngram", 1.0f);
    fields.put("answer", 5.0f);
    fields.put("title", 8.0f);
    fields.put("title.ngram", 1.0f);
    fields.put("summary", 3.0f);
    return fields;
  }
}
