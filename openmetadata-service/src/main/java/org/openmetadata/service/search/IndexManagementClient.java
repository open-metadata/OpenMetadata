package org.openmetadata.service.search;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.openmetadata.search.IndexMapping;

/**
 * Interface for managing search index operations.
 * This interface provides methods for creating, updating, deleting indices
 * and managing index aliases.
 */
public interface IndexManagementClient {

  /**
   * Check if an index exists.
   *
   * @param indexName the name of the index
   * @return true if the index exists, false otherwise
   */
  boolean indexExists(String indexName);

  /** Makes completed writes to the named index visible to subsequent searches. */
  void refreshIndex(String indexName) throws IOException;

  /**
   * Create a new index with the given mapping.
   *
   * @param indexMapping the index mapping configuration
   * @param indexMappingContent the JSON content for index mapping
   */
  void createIndex(IndexMapping indexMapping, String indexMappingContent);

  /**
   * Update an existing index with new mapping.
   *
   * @param indexMapping the index mapping configuration
   * @param indexMappingContent the JSON content for index mapping
   */
  void updateIndex(IndexMapping indexMapping, String indexMappingContent);

  /**
   * Delete an index.
   *
   * @param indexMapping the index mapping configuration
   */
  void deleteIndex(IndexMapping indexMapping);

  /**
   * Create aliases for an index.
   *
   * @param indexMapping the index mapping configuration
   */
  void createAliases(IndexMapping indexMapping);

  /**
   * Add one or more aliases to an index.
   *
   * @param indexMapping the index mapping configuration
   * @param aliasName the alias names to add
   */
  void addIndexAlias(IndexMapping indexMapping, String... aliasName);

  /**
   * Create a new index with the given name and mapping content.
   *
   * @param indexName the name of the index to create
   * @param indexMappingContent the JSON content for index mapping
   */
  void createIndex(String indexName, String indexMappingContent);

  /**
   * Delete an index by name.
   *
   * @param indexName the name of the index to delete
   */
  void deleteIndex(String indexName);

  /**
   * Delete an index with exponential backoff retry strategy.
   * This method retries deletion if it fails due to snapshot operations or transient errors.
   *
   * @param indexName the name of the index to delete
   */
  void deleteIndexWithBackoff(String indexName);

  /**
   * Add aliases to an index.
   *
   * @param indexName the name of the index
   * @param aliases the set of aliases to add
   */
  void addAliases(String indexName, Set<String> aliases);

  /**
   * Remove aliases from an index.
   *
   * @param indexName the name of the index
   * @param aliases the set of aliases to remove
   */
  void removeAliases(String indexName, Set<String> aliases);

  /**
   * Atomically swap aliases from old indices to a new index, optionally deleting concrete indices
   * in the same request. Removing the aliases from old indices, deleting any {@code indicesToRemove}
   * (via {@code remove_index}) and adding the aliases to the new index all happen in a single atomic
   * {@code updateAliases} call.
   *
   * <p>{@code indicesToRemove} is for the first-install / post-orphan shape where the canonical name
   * (e.g. {@code table_search_index}) is still a <em>concrete</em> index sharing the alias name.
   * Deleting it separately before the swap would orphan the alias if the alias add then failed;
   * folding the delete into the atomic request means a failure is a no-op — the concrete index and
   * its live aliases survive — instead of leaving the canonical name pointing at nothing.
   *
   * @param oldIndices the set of old index names to remove aliases from
   * @param newIndex the new index name to add aliases to
   * @param aliases the set of aliases to swap
   * @param indicesToRemove concrete indices to delete atomically within the same request
   * @return true if the swap was successful, false otherwise
   */
  boolean swapAliases(
      Set<String> oldIndices, String newIndex, Set<String> aliases, Set<String> indicesToRemove);

  /** Swap aliases without atomically removing any concrete index. */
  default boolean swapAliases(Set<String> oldIndices, String newIndex, Set<String> aliases) {
    return swapAliases(oldIndices, newIndex, aliases, Set.of());
  }

  /**
   * Get all aliases for an index.
   *
   * @param indexName the name of the index
   * @return set of aliases for the index
   */
  Set<String> getAliases(String indexName);

  /**
   * Get all indices that have a specific alias.
   *
   * @param aliasName the name of the alias
   * @return set of indices that have the alias
   */
  Set<String> getIndicesByAlias(String aliasName);

  /**
   * Get all indices that match the given prefix.
   *
   * @param prefix the prefix to match index names against
   * @return set of indices that start with the prefix
   */
  Set<String> listIndicesByPrefix(String prefix);

  /**
   * Waits until every primary shard of {@code indexName} is allocated, i.e. the index is at least
   * yellow. Writes sent to an index whose primaries are not yet assigned fail with "primary shard
   * is not active" after a minute each, and a node past the low disk watermark is given no new
   * shards at all.
   *
   * @return why the primaries are not allocated within {@code timeout} (timed out, red, or the
   *     cluster could not be asked); empty once they are
   */
  default Optional<String> waitForPrimaryShards(String indexName, Duration timeout) {
    return Optional.empty();
  }

  /**
   * Update mutable index settings on an existing index. Used to flip refresh_interval,
   * number_of_replicas, and translog durability between bulk-build and live-serving values
   * during a reindex. number_of_shards cannot be changed and must be set at creation time.
   *
   * @param indexName the name of the index to update
   * @param settingsJson the inner settings object the OS/ES typed {@code IndexSettings} model
   *     accepts (no outer {@code "index"} wrapper), e.g.
   *     {@code {"refresh_interval": "1s", "number_of_replicas": 1,
   *     "translog": {"durability": "request", "sync_interval": "5s"}}}. Translog fields are
   *     a nested object (NOT dot notation) — the typed {@code IndexSettings._DESERIALIZER}
   *     does not parse {@code "translog.durability"} keys. Implementations bind this to the
   *     search client's {@code IndexSettings} type and submit via {@code PutIndicesSettings}.
   * @throws IllegalStateException if the settings could not be applied, so a caller that must not
   *     go on without them (restoring live settings before promotion) can retry or stop
   */
  default void updateIndexSettings(String indexName, String settingsJson) {
    throw new UnsupportedOperationException(
        "updateIndexSettings is not implemented for this search client");
  }

  /**
   * Force-merge an index down to the given number of segments. Should be called only on
   * read-mostly or freshly-built indexes (e.g. a staged reindex output, just before alias
   * swap). Force-merging a live, write-heavy index hurts performance.
   *
   * @param indexName the index to force-merge
   * @param maxNumSegments target segment count (typically 1 for fully-merged)
   */
  default void forceMerge(String indexName, int maxNumSegments) {
    throw new UnsupportedOperationException("forceMerge is not implemented for this search client");
  }

  record IndexStats(
      String name,
      long documents,
      long indexedOperations,
      int primaryShards,
      int replicaShards,
      long sizeInBytes,
      String health,
      Set<String> aliases) {}

  List<IndexStats> getAllIndexStats() throws IOException;

  /**
   * Get the document count for a specific index. Reads {@code _stats docs.count}, which reflects
   * only documents that have been refreshed into searchable Lucene segments.
   *
   * @param indexName the name of the index
   * @return the number of searchable documents in the index, or -1 if count cannot be determined
   */
  default long getDocumentCount(String indexName) {
    try {
      for (IndexStats stats : getAllIndexStats()) {
        if (stats.name().equals(indexName)) {
          return stats.documents();
        }
      }
    } catch (Exception e) {
      return -1;
    }
    return 0;
  }

  /**
   * The searchable documents served under any of {@code names}, by an index of that name or through
   * an alias, leaving out {@code excludedIndex}; empty when the stats cannot be read. One stats read
   * answers both what is behind a name and how much it holds, so a lookup that failed is never taken
   * for a name nothing serves under. "Unknown" is never reported as zero.
   */
  default OptionalLong servedDocumentCount(Set<String> names, String excludedIndex) {
    OptionalLong served;
    try {
      served =
          OptionalLong.of(
              getAllIndexStats().stream()
                  .filter(stats -> !stats.name().equals(excludedIndex))
                  .filter(
                      stats ->
                          names.contains(stats.name())
                              || stats.aliases().stream().anyMatch(names::contains))
                  .mapToLong(IndexStats::documents)
                  .sum());
    } catch (IOException | RuntimeException e) {
      served = OptionalLong.empty();
    }
    return served;
  }

  /**
   * Get the count of index operations applied to an index ({@code _stats indexing.index_total}).
   * Unlike {@link #getDocumentCount}, this counter increments on every write and is independent of
   * refresh — documents bulk-written with {@code refresh=false} to an index whose
   * {@code refresh_interval} is disabled (as during a staged reindex build) are reflected here even
   * though they are not yet in a searchable segment. Used to decide whether a staged index actually
   * received documents without having to refresh it before promotion.
   *
   * @param indexName the name of the index
   * @return the number of index operations applied, or -1 if it cannot be determined
   */
  default long getIndexedDocumentCount(String indexName) {
    try {
      for (IndexStats stats : getAllIndexStats()) {
        if (stats.name().equals(indexName)) {
          return stats.indexedOperations();
        }
      }
    } catch (Exception e) {
      return -1;
    }
    return 0;
  }
}
