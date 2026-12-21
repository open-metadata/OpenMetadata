package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * The vector index of the configured search engine. Callers reach it through {@code
 * SearchRepository.getVectorIndexService()}, never through an engine class, so every capability
 * here exists on both Elasticsearch and OpenSearch.
 */
public interface VectorIndexService {

  String VECTOR_EMBEDDING_ALIAS = "dataAssetEmbeddings";

  EmbeddingClient getEmbeddingClient();

  /**
   * The engine's kNN clause over the embedding field, for use inside a {@code bool} or {@code
   * function_score} query. Carries the structured filters, the query filter and the context memory
   * visibility rule of {@code parameters}. A captured Search decision controls the compiled row
   * policy and its chunk version guard. {@code parameters.threshold()} is on the cosine score
   * scale {@code (1 + cosine) / 2}; 0 or less means top-k. An index whose mapping has no embedding
   * field contributes no match instead of failing its shard.
   */
  String knnQueryClause(float[] vector, VectorSearchParameters parameters);

  Map<String, Object> generateEmbeddingFields(EntityInterface<?> entity);

  void updateEntityEmbedding(EntityInterface<?> entity, String entityIndexName);

  /**
   * Multi-chunk write path (issue #4789): index one document per body chunk into the dedicated
   * chunk index so long articles are fully retrievable.
   */
  void updateEntityEmbeddingChunks(EntityInterface<?> entity);

  default void updateEntityEmbeddings(
      EntityInterface<?> entity, String indexName, String ontologyBody) {
    updateEntityEmbeddings(entity, indexName);
  }

  /**
   * Remove all chunk documents for the given parent entity (hard/soft delete cleanup). Throws when
   * the live index could not be cleared, so the caller can retry the delete.
   */
  void deleteEntityChunks(String parentId);

  /**
   * {@link #deleteEntityChunks} for many parents, in a few requests per batch rather than a few per
   * parent. Returns, for each parent whose chunks the live index may still hold, why; the caller
   * retries those.
   */
  Map<String, Exception> deleteEntitiesChunks(List<String> parentIds);

  /**
   * Removes, once per chunk index, the chunk documents no chunk header counts, which chunk sets
   * written before the header was a conditional write can hold, and records on the index that it
   * holds none. Returns what was removed, or empty when the index already carried the record or
   * does not exist. Throws when the pass could not finish, and the record stays unset. {@link
   * ChunkSetHealRunner} runs it at startup until it succeeds.
   */
  Optional<ChunkSetsBounded> removeChunksNoHeaderCounts() throws IOException;

  /** What one heal pass removed from {@code index}. */
  record ChunkSetsBounded(String index, int parents, int chunks) {}

  /**
   * Removes, once per chunk index, the chunks of entities that no longer exist or are soft deleted,
   * which recursive deletes left behind before the vector handler cleaned up their descendants, and
   * records on the index that it holds none. {@code live} says which entities exist and are not
   * deleted. Returns what was removed, or empty when the index already carried the record or does
   * not exist. Throws when the pass could not finish, and the record stays unset. {@link
   * ChunkSetHealRunner} runs it at startup, after the heal, until it succeeds. A staged generation
   * starts without the record, so it runs again once a generation goes live.
   */
  Optional<DeletedEntityChunksRemoved> removeChunksOfDeletedEntities(LiveEntities live)
      throws IOException;

  /**
   * Starts, in the background, {@link #removeChunksNoHeaderCounts} and then {@link
   * #removeChunksOfDeletedEntities} on the live chunk index, on one server at a time, until it
   * records both. Startup calls it, and so does a staged generation going live. The first call also
   * starts the check that runs the same pass whenever the live index lacks a record, so a server
   * that stops part way leaves the pass to another.
   */
  void startChunkIndexCleanup();

  /**
   * Whether the live chunk index records both of its one-time cleanups, or there is no live chunk
   * index. Reads the index's metadata only.
   */
  boolean chunkIndexCleanupsRecorded() throws IOException;

  /** Which entities exist and are not soft deleted. */
  @FunctionalInterface
  interface LiveEntities {
    /** Those of {@code ids}, entities of {@code entityType}, that exist and are not deleted. */
    Set<String> of(String entityType, List<String> ids);
  }

  /** How many entities' chunk sets one sweep removed from {@code index}. */
  record DeletedEntityChunksRemoved(String index, int parents) {}

  /**
   * Writes the access fields of each entity, as it is now, over its stored chunks without
   * re-embedding them, so a parent's owner, domain or tag change reaches the chunks of its children.
   * Chunks whose access fingerprint is already current are left alone. Their text and vectors keep
   * the old values until the entity's next update or a reindex re-embeds them.
   */
  default ChunkAccessRefresh refreshChunkAccess(List<? extends EntityInterface<?>> entities) {
    return refreshChunkAccess(
        entities.stream().<UUID>map(EntityInterface::getId).toList(), ids -> entities);
  }

  /**
   * As {@link #refreshChunkAccess(List)} for the entities {@code ids}, which {@code read} reads only
   * after their chunk headers were read, so a write that lands between the two reads is either in
   * the entity read or changes the header version and is detected.
   */
  default ChunkAccessRefresh refreshChunkAccess(
      List<UUID> ids, Function<List<UUID>, List<? extends EntityInterface<?>>> read) {
    return ChunkAccessRefresh.NONE;
  }

  /**
   * Of the entities given, how many had stored chunks and how many of those were rewritten, and the
   * entities whose chunk 0 another writer changed after it was read: their headers were left as that
   * writer wrote them but with no access fingerprint, so they are written again in full when read
   * anew and compared, whoever does it.
   */
  record ChunkAccessRefresh(int stored, int rewritten, List<UUID> changedMeanwhile) {
    public static final ChunkAccessRefresh NONE = new ChunkAccessRefresh(0, 0);

    public ChunkAccessRefresh(int stored, int rewritten) {
      this(stored, rewritten, List.of());
    }

    /** The same counts, with {@code others} reported as changed meanwhile too. */
    public ChunkAccessRefresh withAlsoChanged(List<UUID> others) {
      List<UUID> changed =
          Stream.concat(changedMeanwhile.stream(), others.stream()).distinct().toList();
      return new ChunkAccessRefresh(stored, rewritten, changed);
    }
  }

  /**
   * Strip the embedding fields from an entity document. Entity-doc embedding writes are partial
   * merges, so an entity whose repository stops considering it embeddable would otherwise keep a
   * stale {@code embedding} and stay matchable by kNN.
   */
  void clearEntityEmbedding(String entityIndexName, String entityId);

  /**
   * Combined write: refresh both the legacy entity-doc embedding (read by hybrid search) and the
   * chunk documents (read by the semantic vector path), embedding each chunk once and reusing
   * chunk 0 for the entity doc.
   */
  void updateEntityEmbeddings(EntityInterface<?> entity, String entityIndexName);

  /**
   * Reindex-sink write of prebuilt chunk documents. {@code stagedChunkTarget} is the generation
   * the run staged with {@link #beginStagedChunkRecreate}, or null to write to the live index.
   * Returns false when the chunks could not be written, a miss the caller counts and retries.
   */
  boolean writeEntityChunks(
      String parentId, List<Map<String, Object>> chunkDocs, String stagedChunkTarget);

  /**
   * Reindex-sink backfill of chunk documents for an entity whose stored embedding is reused, into
   * {@code stagedChunkTarget} or, when null, the live index. Returns false when the chunks could
   * not be written, or needed the embedding provider while it was unavailable.
   */
  boolean backfillEntityChunks(EntityInterface<?> entity, String stagedChunkTarget);

  /**
   * Reindex-sink write of an entity's embedding fields into its already indexed document in
   * {@code entityIndexName}, for an entity the run could not embed on its first attempt. Returns
   * false when the document could not be updated, a miss the caller counts.
   */
  boolean writeEntityEmbedding(
      String entityIndexName, String entityId, Map<String, Object> embeddingFields);

  /**
   * The stored entity-doc embeddings a reindex may reuse, keyed by entity id: those whose stored
   * fingerprint equals the current one.
   *
   * @param currentFingerprintById each entity's current fingerprint, computed only when a stored
   *     one exists
   */
  Map<String, JsonNode> getExistingEmbeddingsBatch(
      String indexName, Map<String, Supplier<String>> currentFingerprintById);

  /**
   * The {@code textToLLMContext} of the {@code k} chunks of one parent entity most relevant to
   * {@code query}, applying visibility for {@code subjectContext}.
   */
  default List<String> searchChunksByParent(
      String parentId, String query, int k, SubjectContext subjectContext) {
    return searchChunkHitsByParent(parentId, query, k, subjectContext).stream()
        .map(ChunkHit::textToLLMContext)
        .toList();
  }

  record ChunkHit(int chunkIndex, int chunkCount, String textToLLMContext) {}

  /** Ranked chunks of one parent, including their stored coordinates. */
  List<ChunkHit> searchChunkHitsByParent(
      String parentId, String query, int k, SubjectContext subjectContext);

  /** Ranked chunks of one parent, propagating embedding, search, and memory lookup failures. */
  List<ChunkHit> requireChunkHitsByParent(
      String parentId, String query, int k, SubjectContext subjectContext) throws IOException;

  /** Ranked passages under the captured Search decision, propagating lookup failures. */
  List<ChunkHit> requireChunkHitsByParent(
      String parentId,
      String query,
      int k,
      SubjectContext subjectContext,
      SearchAccessDecision searchAccessDecision)
      throws IOException;

  /**
   * Begins a staged recreate of the chunk index for a full-recreate run and returns the staged
   * generation, or null when nothing was staged and the run reindexes in place.
   */
  String beginStagedChunkRecreate();

  /** Forgets {@code generation} as this node's staged recreate, without touching the index. */
  void clearStagedChunkState(String generation);

  /**
   * Records whether one entity type's staged entity index replaced its live index, for the run
   * that staged {@code runGeneration}. Once every expected type has finalized, the staged chunk
   * generation is checked against the database for deleted entities and promoted when all their
   * entity indexes were.
   */
  void markEntityTypeReindexed(
      String entityType, boolean entityIndexPromoted, String runGeneration);

  /** Routes this participant node's live chunk writes to the run's staged generation as well. */
  void latchParticipantStagedTarget(String staged);

  void clearParticipantStagedTarget();

  default VectorSearchResponse search(
      String query,
      Map<String, List<String>> filters,
      int size,
      int from,
      int k,
      double threshold) {
    return search(query, filters, size, from, k, threshold, null);
  }

  default VectorSearchResponse search(
      String query,
      Map<String, List<String>> filters,
      int size,
      int from,
      int k,
      double threshold,
      String preference) {
    return search(query, filters, size, from, k, threshold, preference, null);
  }

  /**
   * As above, resolving context memory visibility for {@code subjectContext}. A null subject is
   * fail-closed: only org-wide memories match, so a caller that cannot identify its user never sees
   * a restricted one. Callers whose filters already exclude memories can leave it null.
   */
  default VectorSearchResponse search(
      String query,
      Map<String, List<String>> filters,
      int size,
      int from,
      int k,
      double threshold,
      String preference,
      SubjectContext subjectContext) {
    return search(
        new VectorSearchParameters(
            query, filters, size, from, k, threshold, preference, subjectContext, null));
  }

  /** Search with a compiled query filter in addition to the structured vector filters. */
  VectorSearchResponse search(VectorSearchParameters parameters);

  /** Resolve the source anchors of file-extracted memories before ranking and paging. */
  VectorSearchResponse searchFileMemories(VectorSearchParameters parameters);

  String getExistingFingerprint(String indexName, String entityId);

  Map<String, String> getExistingFingerprintsBatch(String indexName, List<String> entityIds);

  String executeGenericRequest(String method, String endpoint, String body);

  default String getIndexAlias() {
    String alias = VECTOR_EMBEDDING_ALIAS;
    try {
      String clusterAlias = Entity.getSearchRepository().getClusterAlias();
      if (clusterAlias != null && !clusterAlias.isEmpty()) {
        alias = clusterAlias + "_" + VECTOR_EMBEDDING_ALIAS;
      }
    } catch (Exception ex) {
      alias = VECTOR_EMBEDDING_ALIAS;
    }
    return alias;
  }
}
