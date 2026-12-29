package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.MaxRetriesExceededException;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.system.BulkIndexOverrides;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.system.IndexSettings;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.ReindexingMetrics;
import org.openmetadata.service.jdbi3.CollectionDAO;

/**
 * Default implementation of RecreateHandler that provides zero-downtime index recreation.
 *
 * <p>Two-phase index settings:
 *
 * <ul>
 *   <li>On staged-index creation: bulk overrides (refresh=-1, replicas=0, translog=async) are
 *       applied so the bulk reindex writes as fast as possible. Nothing reads from the staged
 *       index, so disabling refresh and replicas is safe.
 *   <li>Before alias swap (in {@link #finalizeReindex}): live settings (refresh=1s, replicas=1,
 *       translog=request) are applied so search results stay near-real-time after promotion.
 *       Optionally force-merge to one segment.
 * </ul>
 *
 * <p>Settings come from the {@link EventPublisherJob} configured by the admin via the
 * SearchIndexing application. Callers must invoke {@link #withJobData(EventPublisherJob)} before
 * {@code reCreateIndexes} / {@code finalizeReindex} for settings to take effect; otherwise the
 * handler uses sensible built-in defaults.
 */
@Slf4j
public class DefaultRecreateHandler implements RecreateIndexHandler {

  private static final String REPLICAS = "number_of_replicas";
  private static final String REFRESH_INTERVAL = "refresh_interval";
  private static final String TRANSLOG = "translog";
  private static final String DURABILITY = "durability";
  private static final String SYNC_INTERVAL = "sync_interval";
  private static final String REFRESH_DISABLED = "-1";
  private static final String DEFAULT_LIVE_REFRESH_INTERVAL = "1s";

  /**
   * Attempts per promotion step (settings revert, index listing, alias swap) before the entity is
   * left serving its pre-reindex index. With the backoff below a step gets about a minute, which
   * outlasts a search cluster that is briefly overloaded when the reindex finishes.
   */
  static final int PROMOTION_ATTEMPTS = 6;

  private static final Duration PROMOTION_MAX_BACKOFF = Duration.ofSeconds(60);

  /**
   * How long a new staged index may take to get its primary shards. Normally milliseconds; kept
   * well under the search client's socket timeout (120 s by default) so the wait is not cut off.
   */
  static final Duration STAGED_INDEX_READY_TIMEOUT = Duration.ofSeconds(30);

  private static volatile Duration promotionInitialBackoff = Duration.ofSeconds(2);

  private EventPublisherJob jobData;

  public DefaultRecreateHandler withJobData(EventPublisherJob jobData) {
    this.jobData = jobData;
    return this;
  }

  /** The reindex job driving this run, or null for jobless callers (ops CLI createIndexes). */
  protected EventPublisherJob getJobData() {
    return jobData;
  }

  @Override
  public ReindexContext reCreateIndexes(Set<String> entities) {
    ReindexContext context = new ReindexContext();
    SearchRepository searchRepository = Entity.getSearchRepository();

    if (nullOrEmpty(entities)) {
      return context;
    }

    try {
      for (String entityType : indexesToRecreate(entities, searchRepository)) {
        IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);
        if (indexMapping == null) {
          LOG.warn(
              "No index mapping found for entityType '{}'. Skipping index recreation.", entityType);
          continue;
        }

        recreateIndexFromMapping(context, indexMapping, entityType);
      }
    } catch (RuntimeException e) {
      discardStagedIndexes(context, searchRepository);
      throw e;
    }

    return context;
  }

  /**
   * A run that cannot prepare every staged index never starts, so the staged indexes it already
   * made are deleted and live writes stop being routed to them; left registered, those writes would
   * land in indexes nothing ever promotes.
   */
  @Override
  public void discardStagedIndexes(ReindexContext context) {
    discardStagedIndexes(context, Entity.getSearchRepository());
  }

  private static void discardStagedIndexes(
      ReindexContext context, SearchRepository searchRepository) {
    SearchClient searchClient = searchRepository.getSearchClient();
    for (String entityType : context.getEntities()) {
      context
          .getStagedIndex(entityType)
          .ifPresent(
              stagedIndex ->
                  discardStagedIndex(searchRepository, searchClient, entityType, stagedIndex));
    }
  }

  private static void discardStagedIndex(
      SearchRepository searchRepository,
      SearchClient searchClient,
      String entityType,
      String stagedIndex) {
    try {
      searchClient.deleteIndexWithBackoff(stagedIndex);
    } catch (RuntimeException e) {
      // Best effort: the orphan cleanup removes a staged index this could not delete.
      LOG.warn("Could not delete staged index '{}' after a failed reindex setup", stagedIndex, e);
    } finally {
      searchRepository.unregisterStagedIndex(entityType, stagedIndex);
    }
  }

  /**
   * Columns are indexed while processing tables, not as standalone entities, so recreating the
   * table index also recreates the column index. While column indexing is turned off the column
   * index is not recreated at all.
   */
  private static Set<String> indexesToRecreate(
      Set<String> entities, SearchRepository searchRepository) {
    Set<String> indexes = new LinkedHashSet<>(entities);
    if (!searchRepository.isColumnIndexingEnabled()) {
      indexes.remove(Entity.TABLE_COLUMN);
    } else if (indexes.contains(Entity.TABLE)) {
      indexes.add(Entity.TABLE_COLUMN);
    }
    return indexes;
  }

  @Override
  public boolean finalizeReindex(EntityReindexContext context, boolean reindexSuccess) {
    String entityType = context.getEntityType();
    String canonicalIndex = context.getCanonicalIndex();
    String stagedIndex = context.getStagedIndex();

    SearchRepository searchRepository = Entity.getSearchRepository();
    SearchClient searchClient = searchRepository.getSearchClient();
    IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);

    if (canonicalIndex == null || stagedIndex == null) {
      LOG.error(
          "Cannot finalize reindex for entity '{}'. canonicalIndex={}, stagedIndex={}",
          entityType,
          canonicalIndex,
          stagedIndex);
      return false;
    }

    // Always-promote: partial data is better than no data. When reindex failed but the staged
    // index has documents, promote it. Only delete if truly empty. The exception is a column index
    // whose indexing was turned off while this reindex ran: promoting it would bring it back.
    boolean shouldPromote =
        !isDisabledColumnIndex(searchRepository, entityType)
            && shouldPromoteStagedIndex(searchClient, context, reindexSuccess);

    boolean promoted;
    if (shouldPromote) {
      promoted =
          swapIntoService(searchRepository, searchClient, indexMapping, context, reindexSuccess);
    } else {
      // Nothing to promote (reindex failed and the staged index received zero documents, or column
      // indexing is off). This is an intentional terminal state, not a retryable promotion
      // failure, so report success.
      promoted = true;
      try {
        if (searchClient.indexExists(stagedIndex)) {
          searchClient.deleteIndexWithBackoff(stagedIndex);
          LOG.info(
              "Deleted staged index '{}' after unsuccessful reindex for entity '{}'.",
              stagedIndex,
              entityType);
        }
      } catch (Exception ex) {
        LOG.warn(
            "Failed to delete staged index '{}' for entity '{}' after failure.",
            stagedIndex,
            entityType,
            ex);
      } finally {
        searchRepository.unregisterStagedIndex(entityType, stagedIndex);
      }
    }
    return promoted;
  }

  private static boolean isDisabledColumnIndex(
      SearchRepository searchRepository, String entityType) {
    return Entity.TABLE_COLUMN.equals(entityType) && !searchRepository.isColumnIndexingEnabled();
  }

  /**
   * Decides whether a staged index should be promoted after a reindex. A successful reindex always
   * promotes. A failed reindex promotes only if the staged index actually received documents
   * ("partial data > no data").
   *
   * <p>The emptiness check uses {@code indexing.index_total} (via {@link
   * SearchClient#getIndexedDocumentCount}) rather than {@code docs.count}. The bulk reindex writes
   * documents with {@code refresh=false} to a staged index whose {@code refresh_interval} is
   * disabled for the build, so {@code docs.count} reads 0 until a refresh — and the staged index
   * must NOT be refreshed before promotion. {@code index_total} increments on every write
   * regardless of refresh, so it reflects the successfully-built documents without touching the
   * staged index. Using {@code docs.count} here would read 0 for a fully-built index and delete it,
   * turning a single bad record into total data loss.
   *
   * <p>A run the search cluster stopped by refusing writes is the exception: its staged index is
   * incomplete by construction and the cluster is short of disk, so a live index that still serves
   * documents is kept and the staged copy dropped, which also gives its disk back. This holds even
   * when the entity's counts look successful: an entity that finished before the block was promoted
   * as it finished, so any entity still waiting when the run stopped did not get all its documents
   * written.
   * ADR:2026-12-16-a-reindex-stops-on-a-cluster-write-block-and-keeps-its-live-indexes
   *
   * @return {@code true} to promote (success, received documents, or count indeterminate);
   *     {@code false} when the staged index received zero documents, or the run was stopped by a
   *     write block and the live index serves documents.
   */
  private boolean shouldPromoteStagedIndex(
      SearchClient searchClient, EntityReindexContext context, boolean reindexSuccess) {
    String stagedIndex = context.getStagedIndex();
    String entityType = context.getEntityType();
    boolean shouldPromote = reindexSuccess;
    if (context.isStoppedByWriteBlock() && liveIndexServes(searchClient, context)) {
      shouldPromote = false;
      LOG.warn(
          "Reindex of '{}' was stopped by a search cluster write block; keeping live index '{}' "
              + "and dropping the incomplete staged index '{}'",
          entityType,
          context.getOriginalIndex(),
          stagedIndex);
    } else if (!reindexSuccess) {
      long indexedDocs = searchClient.getIndexedDocumentCount(stagedIndex);
      if (indexedDocs > 0) {
        LOG.info(
            "Reindex failed for entity '{}' but staged index '{}' received {} documents. "
                + "Promoting partial data (partial data > no data).",
            entityType,
            stagedIndex,
            indexedDocs);
        shouldPromote = true;
      } else if (indexedDocs < 0) {
        LOG.warn(
            "Could not determine indexed-doc count for staged index '{}' (entity '{}'). "
                + "Promoting to avoid data loss.",
            stagedIndex,
            entityType);
        shouldPromote = true;
      } else {
        LOG.info(
            "Reindex failed for entity '{}' and staged index '{}' received 0 documents. "
                + "Deleting empty staged index.",
            entityType,
            stagedIndex);
      }
    }
    return shouldPromote;
  }

  /**
   * True when the entity's original or canonical name serves documents from an index other than the
   * staged one, or when that cannot be known: an unknown live index is not replaced by one known to
   * be incomplete.
   */
  private static boolean liveIndexServes(SearchClient searchClient, EntityReindexContext context) {
    final Set<String> liveNames =
        Stream.of(context.getOriginalIndex(), context.getCanonicalIndex())
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    final OptionalLong served =
        searchClient.servedDocumentCount(liveNames, context.getStagedIndex());
    return served.isEmpty() || served.getAsLong() > 0;
  }

  /**
   * Promotes a single entity's staged index immediately after reindexing completes.
   * Uses aliases from indexMapping.json instead of reading from old index.
   */
  public boolean promoteEntityIndex(EntityReindexContext context, boolean reindexSuccess) {
    String entityType = context.getEntityType();
    String stagedIndex = context.getStagedIndex();
    String canonicalIndex = context.getCanonicalIndex();

    SearchRepository searchRepository = Entity.getSearchRepository();
    SearchClient searchClient = searchRepository.getSearchClient();
    IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);

    if (canonicalIndex == null || stagedIndex == null) {
      LOG.error(
          "Cannot promote index for entity '{}'. canonicalIndex={}, stagedIndex={}",
          entityType,
          canonicalIndex,
          stagedIndex);
      return false;
    }

    // Always-promote: check doc count when reindex failed
    boolean shouldPromote = shouldPromoteStagedIndex(searchClient, context, reindexSuccess);

    if (!shouldPromote) {
      try {
        if (searchClient.indexExists(stagedIndex)) {
          searchClient.deleteIndexWithBackoff(stagedIndex);
          LOG.info(
              "Deleted staged index '{}' after unsuccessful reindex for entity '{}'.",
              stagedIndex,
              entityType);
        }
      } catch (Exception ex) {
        LOG.warn(
            "Failed to delete staged index '{}' for entity '{}' after failure.",
            stagedIndex,
            entityType,
            ex);
      } finally {
        searchRepository.unregisterStagedIndex(entityType, stagedIndex);
      }
      // Nothing to promote (empty staged index intentionally discarded) — terminal, not retryable.
      return true;
    }

    return swapIntoService(searchRepository, searchClient, indexMapping, context, reindexSuccess);
  }

  /**
   * Puts the staged index into service: restores its live settings, moves the entity's aliases
   * onto it and deletes the indexes it replaced. Each cluster step is retried, and no alias moves
   * unless the step before it completed, so a cluster that stays unavailable leaves the entity on
   * its pre-reindex index and the staged index in place for the next run's orphan cleanup.
   *
   * <p>Staged-index routing is cleared whatever the outcome. After a swap, canonical and staged
   * resolve to the same index; after a failure, leaving routing active would send live writes to
   * an index nothing reads from.
   */
  private boolean swapIntoService(
      SearchRepository searchRepository,
      SearchClient searchClient,
      IndexMapping indexMapping,
      EntityReindexContext context,
      boolean reindexSuccess) {
    final String entityType = context.getEntityType();
    final String stagedIndex = context.getStagedIndex();
    boolean promoted = false;
    try {
      searchRepository.reconcileStagedEmbeddingMapping(stagedIndex);
      // The bulk-build overrides (refresh=-1, replicas=0, async translog) must not survive into
      // live serving, or live writes stay unsearchable until a manual _refresh.
      applyLiveServingSettings(searchClient, stagedIndex, entityType);
      // Bootstrap creates its empty search indexes before it registers entity repositories.
      if (Entity.TEST_CASE_RESULT.equals(entityType)
          && Entity.hasEntityRepository(Entity.TEST_CASE)) {
        TestCaseResultDomains.beforePromotion(searchRepository, stagedIndex);
      }
      maybeForceMerge(searchClient, stagedIndex, entityType);
      // Aliases come from indexMapping.json, not the context: a participant server rebuilds the
      // context from the staged-index mapping alone, with no aliases in it.
      final Set<String> aliases =
          getAliasesFromMapping(indexMapping, searchRepository.getClusterAlias());
      if (aliases.isEmpty()) {
        abortPromotionWithoutAliases(entityType, stagedIndex);
      } else {
        final Set<String> replaced = swapAliasesOntoStaged(searchClient, context, aliases);
        recordPromoted(context, aliases, reindexSuccess);
        promoted = true;
        deleteReplacedIndexes(searchClient, replaced, entityType);
      }
    } catch (IOException | RuntimeException ex) {
      // Any failure leaves the entity on its pre-reindex index; the finalizer reports it.
      recordPromotionFailed(entityType, stagedIndex, ex);
    } finally {
      searchRepository.unregisterStagedIndex(entityType, stagedIndex);
    }
    return promoted;
  }

  /**
   * Moves the entity's aliases onto the staged index and returns the indexes it replaced. A
   * listing that failed comes back empty; one that lacks the staged index is not trusted, or the
   * swap would leave the old index still holding the aliases.
   */
  private Set<String> swapAliasesOntoStaged(
      SearchClient searchClient, EntityReindexContext context, Set<String> aliases) {
    final String entityType = context.getEntityType();
    final String canonicalIndex = context.getCanonicalIndex();
    final String stagedIndex = context.getStagedIndex();
    final Set<String> replaced =
        new HashSet<>(
            retryPromotionStep(
                "Listing the indexes of '" + canonicalIndex + "'",
                entityType,
                () -> searchClient.listIndicesByPrefix(canonicalIndex),
                indices -> indices != null && indices.contains(stagedIndex)));
    replaced.remove(stagedIndex);
    final Set<String> concreteToRemove =
        resolveCanonicalRemoval(searchClient, canonicalIndex, replaced);
    LOG.debug(
        "Promoting entity '{}': aliases={}, oldIndices={}, stagedIndex={}, concreteToRemove={}",
        entityType,
        aliases,
        replaced,
        stagedIndex,
        concreteToRemove);
    retryPromotionStep(
        "Swapping the aliases of '" + canonicalIndex + "' onto '" + stagedIndex + "'",
        entityType,
        () -> searchClient.swapAliases(replaced, stagedIndex, aliases, concreteToRemove),
        Boolean.TRUE::equals);
    return replaced;
  }

  private void recordPromoted(
      EntityReindexContext context, Set<String> aliases, boolean reindexSuccess) {
    LOG.info(
        "Promoted staged index '{}' to serve entity '{}' (aliases: {}, reindexSuccess: {}).",
        context.getStagedIndex(),
        context.getEntityType(),
        aliases,
        reindexSuccess);
    final ReindexingMetrics metrics = ReindexingMetrics.getInstance();
    if (metrics != null) {
      metrics.recordPromotionSuccess(context.getEntityType());
    }
    stampPromoted(context.getEntityType());
    onStagedIndexPromoted(context);
  }

  private static void recordPromotionFailed(
      String entityType, String stagedIndex, Exception failure) {
    LOG.error(
        "Failed to promote staged index '{}' for entity '{}'; it keeps serving its pre-reindex "
            + "index and the staged index is kept",
        stagedIndex,
        entityType,
        failure);
    final ReindexingMetrics metrics = ReindexingMetrics.getInstance();
    if (metrics != null) {
      metrics.recordPromotionFailure(entityType);
    }
  }

  private static void deleteReplacedIndexes(
      SearchClient searchClient, Set<String> replacedIndexes, String entityType) {
    for (String oldIndex : replacedIndexes) {
      try {
        if (searchClient.indexExists(oldIndex)) {
          searchClient.deleteIndexWithBackoff(oldIndex);
          LOG.info("Cleaned up old index '{}' for entity '{}'.", oldIndex, entityType);
        }
      } catch (RuntimeException deleteEx) {
        LOG.warn(
            "Failed to delete old index '{}' for entity '{}'.", oldIndex, entityType, deleteEx);
      }
    }
  }

  /**
   * Records the current mapping version/hash for a freshly-promoted entity so reindex-drift
   * detection sees the live index as up to date. Stamps on every successful promotion - including
   * the "partial data > no data" path where {@code reindexSuccess} was false - because drift
   * tracks mapping-schema currency (the staged index was built from the current
   * {@code indexMapping.json}), not content completeness. An incomplete reindex surfaces in the
   * reindex job stats/failures, not in mapping drift. Best-effort: a stamping failure must not
   * fail a promotion that already succeeded.
   */
  /**
   * Called once a staged entity index has replaced the live one, unlike the {@code true} that
   * {@link #finalizeReindex} and {@link #promoteEntityIndex} also return when an empty staged index
   * is discarded and the live index stays.
   */
  protected void onStagedIndexPromoted(EntityReindexContext context) {}

  private void stampPromoted(String entityType) {
    CollectionDAO collectionDAO = Entity.getCollectionDAO();
    if (collectionDAO != null) {
      try {
        IndexMappingVersionTracker.create(collectionDAO).updateMappingVersion(entityType);
      } catch (Exception e) {
        LOG.warn("Failed to stamp index mapping version for entity '{}'", entityType, e);
      }
    }
  }

  /**
   * Aborts promotion when no aliases resolved for the staged index. Critically this skips the
   * old-index cleanup: deleting the previously serving index while no alias points at the staged
   * index would orphan the canonical alias and surface to users as
   * "Failed to find index openmetadata_*_search_index". The staged index is retained (its routing
   * is cleared by the caller's finally block) so a subsequent reindex can recover.
   */
  private void abortPromotionWithoutAliases(String entityType, String stagedIndex) {
    LOG.error(
        "Entity '{}': no aliases resolved for staged index '{}'. Skipping alias swap and old-index "
            + "cleanup to avoid orphaning the canonical alias. Staged index retained; reindex must "
            + "be retried.",
        entityType,
        stagedIndex);
    ReindexingMetrics metrics = ReindexingMetrics.getInstance();
    if (metrics != null) {
      metrics.recordPromotionFailure(entityType);
    }
  }

  /**
   * Resolves how the canonical index name participates in the alias swap and prunes it from {@code
   * oldIndicesToDelete}.
   *
   * <ul>
   *   <li><b>Concrete index sharing the alias name</b> (the first-install / post-orphan shape): it
   *       is returned so the caller hands it to {@link SearchClient#swapAliases(Set, String, Set,
   *       Set)} for an atomic {@code remove_index}. Deleting it in a separate step before the swap
   *       opens a window where the index is gone but the alias is not yet attached — if the alias
   *       add then fails (e.g. the delete has not propagated, so OS/ES still sees an index with the
   *       alias name), the canonical name resolves to nothing and users hit "Failed to find index
   *       openmetadata_*_search_index".
   *   <li><b>Already an alias</b>: it is simply dropped from the delete set — the swap moves it
   *       atomically, and a delete-by-name on an alias would fail ("matches an alias") and burn
   *       retry backoff.
   * </ul>
   *
   * @return the concrete indices (0 or 1) to remove atomically within the swap
   */
  private Set<String> resolveCanonicalRemoval(
      SearchClient searchClient, String canonicalIndex, Set<String> oldIndicesToDelete) {
    Set<String> concreteToRemove = new HashSet<>();
    if (oldIndicesToDelete.contains(canonicalIndex)) {
      boolean isConcreteIndex =
          searchClient.getIndicesByAlias(canonicalIndex).isEmpty()
              && searchClient.indexExists(canonicalIndex);
      if (isConcreteIndex) {
        concreteToRemove.add(canonicalIndex);
      }
      oldIndicesToDelete.remove(canonicalIndex);
    }
    return concreteToRemove;
  }

  /**
   * Gets aliases from indexMapping.json configuration.
   */
  private Set<String> getAliasesFromMapping(IndexMapping indexMapping, String clusterAlias) {
    Set<String> aliases = new HashSet<>();

    if (indexMapping == null) {
      return aliases;
    }

    // Add parent aliases (e.g., "all", "dataAsset")
    if (indexMapping.getParentAliases(clusterAlias) != null) {
      indexMapping.getParentAliases(clusterAlias).stream()
          .filter(alias -> alias != null && !alias.isBlank())
          .forEach(aliases::add);
    }

    // Data Insights aliases (e.g., "di-data-assets-testcaseresolutionstatus") are '-' joined
    indexMapping.getDataInsightAliases(clusterAlias).stream()
        .filter(alias -> alias != null && !alias.isBlank())
        .forEach(aliases::add);

    // Add short alias (e.g., "table")
    String shortAlias = indexMapping.getAlias(clusterAlias);
    if (!nullOrEmpty(shortAlias)) {
      aliases.add(shortAlias);
    }

    // Add canonical index name as alias (e.g., "table_search_index")
    String indexName = indexMapping.getIndexName(clusterAlias);
    if (!nullOrEmpty(indexName)) {
      aliases.add(indexName);
    }

    return aliases;
  }

  protected void recreateIndexFromMapping(
      ReindexContext context, IndexMapping indexMapping, String entityType) {
    if (indexMapping == null) {
      LOG.warn("IndexMapping is null for entityType '{}'. Cannot recreate index.", entityType);
      return;
    }

    if (context == null) {
      LOG.warn("ReindexContext is null for entityType '{}'. Cannot recreate index.", entityType);
      return;
    }

    SearchRepository searchRepository = Entity.getSearchRepository();
    String clusterAlias = searchRepository.getClusterAlias();
    SearchClient searchClient = searchRepository.getSearchClient();

    String canonicalIndexName = indexMapping.getIndexName(clusterAlias);
    String activeIndexName = canonicalIndexName;

    if (!searchClient.indexExists(canonicalIndexName)) {
      Set<String> aliasTargets =
          searchClient.getIndicesByAlias(indexMapping.getAlias(clusterAlias));
      if (!aliasTargets.isEmpty()) {
        activeIndexName = aliasTargets.iterator().next();
        LOG.debug(
            "Resolved active index '{}' for entity '{}' via alias '{}'.",
            activeIndexName,
            entityType,
            indexMapping.getAlias(clusterAlias));
      } else {
        LOG.debug(
            "No existing index or alias found for entity '{}'. Rebuilding from scratch.",
            entityType);
        activeIndexName = null;
      }
    }

    String mappingContent = searchRepository.readIndexMapping(indexMapping);
    if (mappingContent == null) {
      LOG.warn(
          "Unable to read index mapping content for '{}'. Cannot recreate index.",
          canonicalIndexName);
      return;
    }

    String stagedIndexName = buildStagedIndexName(canonicalIndexName);
    searchClient.createIndex(
        stagedIndexName, withNumberOfShards(mappingContent, resolveLiveSettings(entityType)));
    awaitStagedPrimaries(searchClient, stagedIndexName, entityType);
    applyBulkBuildSettings(searchClient, stagedIndexName, entityType);
    searchRepository.registerStagedIndex(entityType, stagedIndexName);

    // Aliases to attach come solely from indexMapping.json (short alias + parent aliases + raw
    // canonical index name) — never from whatever happens to be on the live index in ES. Reading
    // existing aliases off the cluster is non-deterministic (it propagates stray/leftover aliases),
    // adds a cluster round-trip and failure point, and diverges from the distributed promotion path
    // (promoteEntityIndex). Both paths now funnel through the same getAliasesFromMapping helper.
    Set<String> aliasesFromMapping = getAliasesFromMapping(indexMapping, clusterAlias);
    context.add(
        entityType,
        canonicalIndexName,
        activeIndexName,
        stagedIndexName,
        aliasesFromMapping,
        indexMapping.getAlias(clusterAlias),
        indexMapping.getParentAliases(clusterAlias));

    LOG.info(
        "Created staged index '{}' for entity '{}' using provided IndexMapping.",
        stagedIndexName,
        entityType);
  }

  /**
   * Shards are fixed at creation, so a configured numberOfShards goes into the staged index's
   * creation body and replaces a mapping pin.
   * ADR:2026-11-09-staged-index-shard-count-comes-from-live-index-settings
   */
  static String withNumberOfShards(String mappingContent, IndexSettings live) {
    requirePositiveShards(live);
    String creationBody = mappingContent;
    if (live != null && live.getNumberOfShards() != null) {
      ObjectNode root = (ObjectNode) JsonUtils.readTree(mappingContent);
      root.withObject("/settings/index").put("number_of_shards", live.getNumberOfShards());
      creationBody = JsonUtils.pojoToJson(root);
    }
    return creationBody;
  }

  // The trigger payload skips the schema minimum, so a bad value must fail the run here.
  public static void requirePositiveShards(IndexSettings settings) {
    Integer shards = settings == null ? null : settings.getNumberOfShards();
    if (shards != null && shards < 1) {
      throw new IllegalArgumentException("numberOfShards must be at least 1, got " + shards);
    }
  }

  /**
   * Stops the run before any document is written when a staged index's primary shards are not
   * allocated. Bulk writes to such an index fail with "primary shard is not active" after a minute
   * each, and on a cluster past its low disk watermark the shards are never allocated at all.
   */
  private static void awaitStagedPrimaries(
      SearchClient searchClient, String stagedIndex, String entityType) {
    final Optional<String> notReady =
        searchClient.indexExists(stagedIndex)
            ? searchClient.waitForPrimaryShards(stagedIndex, STAGED_INDEX_READY_TIMEOUT)
            : Optional.of("the index does not exist");
    if (notReady.isPresent()) {
      deleteHalfMadeIndex(searchClient, stagedIndex);
      throw new IllegalStateException(
          String.format(
              "Staged index '%s' for '%s' was not created or its primary shards were not allocated"
                  + " (%s); check the search nodes' disk watermarks and shard limits",
              stagedIndex, entityType, notReady.get()));
    }
  }

  private static void deleteHalfMadeIndex(SearchClient searchClient, String stagedIndex) {
    try {
      searchClient.deleteIndexWithBackoff(stagedIndex);
    } catch (RuntimeException e) {
      LOG.warn("Could not delete staged index '{}' that never became ready", stagedIndex, e);
    }
  }

  private String buildStagedIndexName(String originalIndexName) {
    return String.format("%s_rebuild_%d", originalIndexName, System.currentTimeMillis());
  }

  /**
   * Applied to a freshly-created staged index, before the bulk reindex starts writing to it.
   * Disables refresh and replicas so writes go straight to disk without indexing-side
   * amplification. Reverted by {@link #applyLiveServingSettings} before alias swap.
   */
  private void applyBulkBuildSettings(
      SearchClient searchClient, String stagedIndex, String entityType) {
    final BulkIndexOverrides overrides = jobData != null ? jobData.getBulkIndexSettings() : null;
    final String json = buildBulkSettingsJson(overrides);
    if (json != null) {
      LOG.info(
          "Applying bulk-build index settings to staged index '{}' for entity '{}': {}",
          stagedIndex,
          entityType,
          json);
      try {
        searchClient.updateIndexSettings(stagedIndex, json);
      } catch (IllegalStateException e) {
        // The bulk settings only speed up the build; without them the index is still correct.
        LOG.warn(
            "Could not apply bulk-build settings to staged index '{}' for entity '{}'; building it"
                + " with its default settings: {}",
            stagedIndex,
            entityType,
            e.getMessage());
      }
    }
  }

  /**
   * Applied to the staged index immediately before the alias swap. Restores production-grade
   * read settings (refresh interval, replica count, durable translog). Per-entity overrides take
   * precedence over the global liveIndexSettings.
   *
   * <p>Safety guarantee: every bulk-override field gets a corresponding revert. If the admin's
   * configured {@code liveIndexSettings} is missing fields that {@code bulkIndexSettings}
   * disabled (e.g. bulk sets {@code refresh_interval=-1} and {@code translog.durability=async}
   * but {@code liveIndexSettings} only sets {@code translogDurability=request}), this method
   * fills the gaps with safe live defaults so the promoted index never inherits unsearchable
   * or non-durable bulk values. The merge order is: built-in safety defaults, then admin's
   * {@code liveIndexSettings}, last-write-wins.
   */
  private void applyLiveServingSettings(
      SearchClient searchClient, String stagedIndex, String entityType) {
    IndexSettings settings = resolveLiveSettings(entityType);
    String json =
        buildRevertJson(settings, jobData != null ? jobData.getBulkIndexSettings() : null);
    if (json == null) {
      return;
    }
    LOG.info(
        "Applying live serving settings to staged index '{}' for entity '{}': {}",
        stagedIndex,
        entityType,
        json);
    // Serving an index with the bulk settings (refresh off, no replicas) is worse than not
    // promoting it, so this must succeed before any alias moves.
    retryPromotionStep(
        "Restoring live settings on '" + stagedIndex + "'",
        entityType,
        () -> {
          searchClient.updateIndexSettings(stagedIndex, json);
          return Boolean.TRUE;
        },
        Boolean.TRUE::equals);
  }

  /**
   * Runs one promotion step against the search cluster, retrying with backoff while it throws or
   * returns a result {@code done} rejects. Throws {@link PromotionStepFailedException} once the
   * attempts are used up, so the caller moves no alias on the strength of an unfinished step.
   */
  static <T> T retryPromotionStep(
      String step, String entityType, Supplier<T> action, Predicate<T> done) {
    RetryConfig config =
        RetryConfig.<T>custom()
            .maxAttempts(PROMOTION_ATTEMPTS)
            .intervalFunction(
                IntervalFunction.ofExponentialBackoff(
                    promotionInitialBackoff, 2.0, PROMOTION_MAX_BACKOFF))
            .retryExceptions(Exception.class)
            .retryOnResult(result -> !done.test(result))
            .failAfterMaxAttempts(true)
            .build();
    Retry retry = Retry.of("reindex-promotion", config);
    retry
        .getEventPublisher()
        .onRetry(
            event ->
                LOG.warn(
                    "{} for entity '{}' did not succeed (attempt {}/{}): {}; retrying in {} ms",
                    step,
                    entityType,
                    event.getNumberOfRetryAttempts(),
                    PROMOTION_ATTEMPTS,
                    event.getLastThrowable() != null
                        ? event.getLastThrowable().getMessage()
                        : "the cluster did not confirm it",
                    event.getWaitInterval().toMillis()));
    try {
      return Retry.decorateSupplier(retry, action).get();
    } catch (MaxRetriesExceededException e) {
      throw new PromotionStepFailedException(
          String.format(
              "%s for entity '%s' was not confirmed after %d attempts",
              step, entityType, PROMOTION_ATTEMPTS),
          e);
    } catch (RuntimeException e) {
      throw new PromotionStepFailedException(
          String.format(
              "%s for entity '%s' failed after %d attempts: %s",
              step, entityType, PROMOTION_ATTEMPTS, e.getMessage()),
          e);
    }
  }

  /** Makes promotion retries wait {@code initialBackoff} instead of seconds, until closed. */
  static AutoCloseable usePromotionBackoffForTesting(Duration initialBackoff) {
    Duration previous = promotionInitialBackoff;
    promotionInitialBackoff = initialBackoff;
    return () -> promotionInitialBackoff = previous;
  }

  /** A promotion step that never completed; the entity keeps serving its pre-reindex index. */
  static final class PromotionStepFailedException extends RuntimeException {
    PromotionStepFailedException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /**
   * Compose the live-revert JSON. For every field that the bulk overrides actually applied,
   * ensure the live JSON sets a value — falling back to safe defaults (refresh=1s,
   * replicas=1, durability=request) if the admin's liveIndexSettings doesn't supply one.
   * Fields the bulk phase did not touch only appear in the output if the admin explicitly
   * set them on liveIndexSettings (no-change otherwise).
   */
  static String buildRevertJson(IndexSettings live, BulkIndexOverrides bulk) {
    if (live == null && bulk == null) {
      return null;
    }
    String refresh = pickRefreshInterval(live, bulk);
    Integer replicas = pickReplicas(live, bulk);
    String translogDurability = pickTranslogDurability(live, bulk);
    String translogSyncInterval = pickTranslogSyncInterval(live, bulk);

    ObjectNode body = JsonUtils.getObjectNode();
    if (replicas != null) {
      body.put(REPLICAS, replicas);
    }
    if (refresh != null) {
      body.put(REFRESH_INTERVAL, refresh);
    }
    ObjectNode translog = null;
    if (translogDurability != null) {
      translog = body.putObject(TRANSLOG);
      translog.put(DURABILITY, translogDurability);
    }
    if (translogSyncInterval != null) {
      if (translog == null) {
        translog = body.putObject(TRANSLOG);
      }
      translog.put(SYNC_INTERVAL, translogSyncInterval);
    }
    if (body.size() == 0) {
      return null;
    }
    return body.toString();
  }

  private static String pickRefreshInterval(IndexSettings live, BulkIndexOverrides bulk) {
    String refreshInterval = null;
    if (live != null && live.getRefreshInterval() != null) {
      refreshInterval = live.getRefreshInterval();
    } else if (bulk != null && bulk.getRefreshInterval() != null) {
      refreshInterval = DEFAULT_LIVE_REFRESH_INTERVAL; // bulk disabled refresh; restore default
    }
    if (isRefreshDisabled(refreshInterval)) {
      LOG.warn(
          "Configured live refresh_interval '{}' disables refresh and would leave the promoted "
              + "index unsearchable until a manual _refresh. Overriding to '{}' so documents stay "
              + "searchable after promotion.",
          refreshInterval,
          DEFAULT_LIVE_REFRESH_INTERVAL);
      refreshInterval = DEFAULT_LIVE_REFRESH_INTERVAL;
    }
    return refreshInterval;
  }

  /**
   * A {@code refresh_interval} of {@code -1} disables refresh entirely. That is correct for a
   * staged index nothing reads from, but as a <em>live</em> serving value it leaves newly indexed
   * documents invisible to search until a manual {@code _refresh} — the "reindex finishes but the
   * page is empty" symptom. The live-revert must never apply it, regardless of what the admin
   * configured on {@code liveIndexSettings} or what fell back from the bulk overrides.
   */
  private static boolean isRefreshDisabled(String refreshInterval) {
    return refreshInterval != null && REFRESH_DISABLED.equals(refreshInterval.trim());
  }

  private static Integer pickReplicas(IndexSettings live, BulkIndexOverrides bulk) {
    if (live != null && live.getNumberOfReplicas() != null) {
      return live.getNumberOfReplicas();
    }
    if (bulk != null && bulk.getNumberOfReplicas() != null) {
      return 1; // bulk dropped replicas; restore HA default
    }
    return null;
  }

  private static String pickTranslogDurability(IndexSettings live, BulkIndexOverrides bulk) {
    if (live != null && live.getTranslogDurability() != null) {
      return live.getTranslogDurability().value();
    }
    if (bulk != null && bulk.getTranslogDurability() != null) {
      return "request"; // bulk used async; restore durable default
    }
    return null;
  }

  private static String pickTranslogSyncInterval(IndexSettings live, BulkIndexOverrides bulk) {
    if (live != null && live.getTranslogSyncInterval() != null) {
      return live.getTranslogSyncInterval();
    }
    if (bulk != null && bulk.getTranslogSyncInterval() != null) {
      return "5s"; // bulk used relaxed sync; restore default
    }
    return null;
  }

  private IndexSettings resolveLiveSettings(String entityType) {
    if (jobData == null) {
      return null;
    }
    Map<String, IndexSettings> overrides = jobData.getLiveIndexSettingsByEntity();
    if (overrides != null && entityType != null && overrides.containsKey(entityType)) {
      return overrides.get(entityType);
    }
    return jobData.getLiveIndexSettings();
  }

  private void maybeForceMerge(SearchClient searchClient, String stagedIndex, String entityType) {
    BulkIndexOverrides overrides = jobData != null ? jobData.getBulkIndexSettings() : null;
    if (overrides == null || !Boolean.TRUE.equals(overrides.getForceMergeOnPromote())) {
      return;
    }
    LOG.info(
        "Force-merging staged index '{}' (entity '{}') before promotion", stagedIndex, entityType);
    searchClient.forceMerge(stagedIndex, 1);
  }

  /**
   * Build the OS/ES PUT _settings JSON body for bulk-build phase. Returns null if no overrides
   * are configured (in which case the index keeps the cluster defaults from creation time).
   * Uses Jackson so admin-supplied string values (refreshInterval, syncInterval) are properly
   * escaped, and translog fields land in a nested object — the shape the typed OS/ES
   * {@code IndexSettings} model expects when {@code _DESERIALIZER} parses the body.
   */
  static String buildBulkSettingsJson(BulkIndexOverrides overrides) {
    if (overrides == null) {
      return null;
    }
    ObjectNode body = JsonUtils.getObjectNode();
    if (overrides.getNumberOfReplicas() != null) {
      body.put(REPLICAS, overrides.getNumberOfReplicas());
    }
    if (overrides.getRefreshInterval() != null) {
      body.put(REFRESH_INTERVAL, overrides.getRefreshInterval());
    }
    ObjectNode translog = null;
    if (overrides.getTranslogDurability() != null) {
      translog = body.putObject(TRANSLOG);
      translog.put(DURABILITY, overrides.getTranslogDurability().value());
    }
    if (overrides.getTranslogSyncInterval() != null) {
      if (translog == null) {
        translog = body.putObject(TRANSLOG);
      }
      translog.put(SYNC_INTERVAL, overrides.getTranslogSyncInterval());
    }
    if (body.size() == 0) {
      return null;
    }
    return body.toString();
  }
}
