package org.openmetadata.service.cache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntSupplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.util.PostCommitActionQueue;

/**
 * Read-through cache for paginated entity listing counts (e.g. {@code paging.total} for
 * {@code GET /api/v1/<entity>}). Entity-list endpoints recompute {@code count(*) WHERE ...}
 * on every call before returning even a single-row page; on tables in the hundreds of
 * thousands of rows that one count dominates listing latency, especially when the planner
 * falls back to a parallel seq scan (no index-only scan, stale stats).
 *
 * <p>Each entity type's list-count hash holds a generation. Filter counts live in a separate
 * hash keyed by that generation. A reader uses the same generation for its lookup and fill, so
 * deleting the generation after commit also invalidates counts still being computed. Keeping
 * the generation in the original hash lets older servers invalidate it during a rolling upgrade.
 * Both hashes expire after {@link CacheConfig#listCountTtlSeconds}. Filling a count only refreshes
 * the data hash, leaving the generation's expiry as a backstop for a missed invalidation.
 *
 * <p>Because invalidation is write-driven, a filter whose row set changes <em>without</em> a write
 * can never be cached safely: see {@link ListFilter#isTimeDependent()}, which {@link #getOrCompute}
 * treats like a bypass. The announcement window filters are the case in point — an announcement
 * crossing its start or end time changes the count with nothing to invalidate on.
 *
 * <p>The actual listing data is always live — {@code dao.listAfter} reads from the DB on every
 * call — only {@code paging.total} can ever be stale. Falls back transparently to the supplier
 * when Redis is disabled or unavailable.
 */
@Slf4j
public final class ListCountCache {

  private static final String VERSION_FIELD = "version";

  /** Cached per-thread SHA-1 digester. SHA-1 is mandated by every Java SE provider; instantiate
   * once per thread and reuse via {@link MessageDigest#reset()} to keep the per-call cost out of
   * hot list endpoints. */
  private static final ThreadLocal<MessageDigest> SHA1 =
      ThreadLocal.withInitial(
          () -> {
            try {
              return MessageDigest.getInstance("SHA-1");
            } catch (NoSuchAlgorithmException e) {
              throw new IllegalStateException("SHA-1 unavailable from JVM provider", e);
            }
          });

  private ListCountCache() {}

  /**
   * Returns the cached count for {@code (entityType, filter)}, or computes via {@code supplier}
   * and populates the cache on a miss. Any cache I/O failure logs at debug and degrades to a
   * direct compute — listing must not fail because Redis is down.
   */
  public static int getOrCompute(String entityType, ListFilter filter, IntSupplier supplier) {
    final CacheProvider provider = CacheBundle.getCacheProvider();
    final CacheConfig config = CacheBundle.getCacheConfig();
    final boolean cacheable =
        !EntityCacheBypass.isSkipped()
            && !filter.isTimeDependent()
            && !filter.isScopedToCaller()
            && cacheAvailable(provider, config)
            && config.listCountTtlSeconds > 0;
    return cacheable
        ? readOrFill(provider, config, entityType, filter, supplier)
        : supplier.getAsInt();
  }

  private static int readOrFill(
      CacheProvider provider,
      CacheConfig config,
      String entityType,
      ListFilter filter,
      IntSupplier supplier) {
    final Duration ttl = Duration.ofSeconds(config.listCountTtlSeconds);
    final String hashKey = currentCountHash(provider, buildHashKey(entityType, config), ttl);
    final String filterHash = hashFilter(filter);
    final Integer cached =
        hashKey == null ? null : readCachedCount(provider, hashKey, filterHash, entityType);
    final int count;
    if (cached != null) {
      count = cached;
    } else {
      count = supplier.getAsInt();
      if (hashKey != null) {
        writeCachedCount(provider, hashKey, filterHash, count, ttl);
      }
    }
    return count;
  }

  private static String currentCountHash(CacheProvider provider, String key, Duration ttl) {
    String hashKey = null;
    try {
      final Optional<String> current = provider.hget(key, VERSION_FIELD);
      if (current.isPresent()) {
        hashKey = key + ":" + current.get();
      } else {
        // Concurrent initializers can each fill their own generation. Only the last is reachable.
        final String version = UUID.randomUUID().toString();
        if (provider.tryHset(key, Map.of(VERSION_FIELD, version), ttl)) {
          hashKey = key + ":" + version;
        }
      }
    } catch (RuntimeException e) {
      LOG.debug("listCount cache version unavailable for {}", key, e);
    }
    return hashKey;
  }

  /**
   * Read a cached count, returning null on miss or any failure. Evicts the field on parse failure
   * so the next caller writes a clean value instead of looping on a corrupt field until TTL.
   */
  private static Integer readCachedCount(
      CacheProvider provider, String hashKey, String filterHash, String entityType) {
    try {
      Optional<String> cached = provider.hget(hashKey, filterHash);
      if (cached.isEmpty()) {
        return null;
      }
      try {
        return Integer.parseInt(cached.get());
      } catch (NumberFormatException e) {
        evictCorruptField(provider, hashKey, filterHash, entityType);
        return null;
      }
    } catch (Exception e) {
      LOG.debug("listCount cache read failed for {}: {}", entityType, e.getMessage());
      return null;
    }
  }

  private static void evictCorruptField(
      CacheProvider provider, String hashKey, String filterHash, String entityType) {
    LOG.debug(
        "listCount cache had non-integer value for {} field {}; evicting", entityType, filterHash);
    try {
      provider.hdel(hashKey, filterHash);
    } catch (Exception evictFail) {
      LOG.debug(
          "listCount cache hdel after parse failure failed for {}: {}",
          entityType,
          evictFail.getMessage());
    }
  }

  private static void writeCachedCount(
      CacheProvider provider, String hashKey, String filterHash, int count, Duration ttl) {
    try {
      provider.hset(hashKey, Map.of(filterHash, String.valueOf(count)), ttl);
    } catch (Exception e) {
      LOG.debug("listCount cache write failed for {}: {}", hashKey, e.getMessage());
    }
  }

  /**
   * Drop every cached filter variant for an entity type in one DEL. Wired into
   * {@code postCreate}, {@code postDelete}, and {@code restoreEntity} on {@link
   * org.openmetadata.service.jdbi3.EntityRepository EntityRepository} so {@code paging.total}
   * reflects state changes within a round-trip rather than waiting out the TTL window. An update
   * invalidates only when it changes the entity's lifecycle stage, which moves it between
   * stage-filtered listings. Routine updates (description, tags, owners) deliberately do not —
   * they don't change the count, and over-invalidation would defeat the cache on heavy editing
   * workloads.
   */
  public static void invalidate(String entityType) {
    PostCommitActionQueue.runOrDefer(() -> invalidateCommittedCount(entityType));
  }

  private static void invalidateCommittedCount(String entityType) {
    final CacheProvider provider = CacheBundle.getCacheProvider();
    final CacheConfig config = CacheBundle.getCacheConfig();
    if (!EntityCacheBypass.isSkipped() && cacheAvailable(provider, config)) {
      try {
        provider.del(buildHashKey(entityType, config));
      } catch (RuntimeException e) {
        LOG.debug("listCount cache invalidate failed for {}: {}", entityType, e.getMessage());
      }
    }
  }

  private static boolean cacheAvailable(CacheProvider provider, CacheConfig config) {
    return provider != null && provider.available() && config != null && config.redis != null;
  }

  private static String buildHashKey(String entityType, CacheConfig config) {
    return new CacheKeys(config.redis.keyspace).listCount(entityType);
  }

  /**
   * Build a deterministic 16-hex-char field key for a filter. Two filters that hit the same SQL
   * count must produce the same key; two that hit different counts must not.
   *
   * <p>Canonicalization uses {@link ListFilter#getInclude()} (the Include enum drives the deleted
   * predicate at the SQL level) plus the {@code queryParams} map sorted by key. Same-shaped
   * filter regardless of {@code addQueryParam} call order produces the same key.
   *
   * <p><b>Encoding is length-prefixed</b>, not delimiter-based. User-controlled values
   * (e.g. {@code nameFilter}, {@code *Regex} params) can contain any character, including
   * whatever separator we'd otherwise pick — concatenating with {@code |} or {@code =} would
   * let a value like {@code "foo|service=bar"} collide with the two-key map
   * {@code {nameFilter=foo, service=bar}}. Each key and value is fed to the digest as
   * {@code [4-byte BE length][bytes]}, so no value can be confused with a key/value separator.
   *
   * <p><b>Mutation contract</b>: {@link ListFilter#getCondition()} mutates {@code queryParams} as
   * a side-effect (it adds derived bind params like {@code serviceHash}, {@code ownerIdParam},
   * {@code databaseSchemaHashExact}, etc.). The hash is computed from whatever shape
   * {@code queryParams} has at the moment {@code hashFilter} is called. Callers must therefore
   * invoke {@link #getOrCompute} BEFORE any code path that calls {@link ListFilter#getCondition()}
   * — i.e. before {@code dao.listAfter / listBefore / listCount}. {@link
   * org.openmetadata.service.jdbi3.EntityRepository EntityRepository}'s list methods follow this
   * ordering. Inside {@link #getOrCompute} itself, hashing happens before the supplier runs, so
   * the supplier's own {@code dao.listCount(filter)} mutation does not affect the hash for this
   * call. Subsequent calls in the same request see post-mutation queryParams; that's fine —
   * each request gets a fresh {@link ListFilter} instance.
   *
   * <p>Bytes are hashed under {@link StandardCharsets#UTF_8} so cross-environment / cross-JVM
   * deployments produce identical keys regardless of platform default charset.
   *
   * <p>Returned value is the first 16 hex chars of the SHA-1 digest (64 bits). Truncation keeps
   * the Redis hash field short; collision probability is negligible for any realistic number of
   * filter variants per entity type.
   */
  // Package-private for test access.
  static String hashFilter(ListFilter filter) {
    MessageDigest digest = SHA1.get();
    digest.reset();
    feed(digest, "include");
    feed(digest, String.valueOf(filter.getInclude()));
    Map<String, String> params = filter.getQueryParams();
    if (params != null && !params.isEmpty()) {
      params.entrySet().stream()
          .sorted(Map.Entry.comparingByKey())
          .forEach(
              e -> {
                feed(digest, e.getKey());
                feed(digest, e.getValue() == null ? "" : e.getValue());
              });
    }
    return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
  }

  /** Feed a string to the digest as {@code [4-byte BE length][UTF-8 bytes]} — unambiguous, so no
   *  user-supplied value can be confused with a separator. */
  private static void feed(MessageDigest digest, String s) {
    byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
