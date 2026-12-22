package org.openmetadata.service.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.monitoring.RequestLatencyContext;

/**
 * Cache for paginated children listings of a hierarchical entity (today: containers). Keyed by
 * the parent's FQN + a per-parent version stamp + page coordinates {@code (limit, offset)}.
 *
 * <p>Invalidation uses version-stamp rotation rather than per-page deletes: any change to the
 * parent's children list (a child create / update / delete / move) writes a fresh version
 * value at the {@code childrenVersion} key, which makes every previously-cached page key
 * unreachable in one Redis SET. The orphaned page entries TTL-expire on their own — no
 * SCAN-and-delete fanout needed and no per-page bookkeeping.
 *
 * <p>A missing version starts a fresh generation so expiry or eviction of the stamp cannot
 * make an old page reachable again.
 *
 * <p>Currently {@link Container}-specific because that's the only entity type with a
 * {@code /children} sub-resource. If we add it elsewhere, generalise the value type via
 * {@link TypeReference} parameterisation.
 */
@Slf4j
public class ChildrenPageCache {
  private static final TypeReference<ResultList<Container>> PAGE_REF = new TypeReference<>() {};

  private final CacheProvider cache;
  private final CacheKeys keys;
  private final CacheConfig config;

  public ChildrenPageCache(CacheProvider cache, CacheKeys keys, CacheConfig config) {
    this.cache = cache;
    this.keys = keys;
    this.config = config;
  }

  public record PageRequest(
      String entityType, String parentFqn, int limit, int offset, Include include) {}

  /** Bind a cache miss to the generation that was current before the database read. */
  public ResultList<Container> getOrCompute(
      PageRequest request, Supplier<ResultList<Container>> load) {
    final String key;
    ResultList<Container> page;
    try (var ignored = RequestLatencyContext.phase("listChildrenCacheGet")) {
      key = pageKey(request);
      page = readPage(key);
    }
    if (page == null) {
      page = load.get();
      writePage(key, page);
    }
    return page;
  }

  public ResultList<Container> get(
      String entityType, String parentFqn, int limit, int offset, Include include) {
    return readPage(pageKey(new PageRequest(entityType, parentFqn, limit, offset, include)));
  }

  private ResultList<Container> readPage(String key) {
    ResultList<Container> page = null;
    if (key != null) {
      try {
        final Optional<String> json = cache.get(key);
        if (json.isPresent()) {
          page = JsonUtils.readValue(json.get(), PAGE_REF);
        }
      } catch (RuntimeException e) {
        LOG.warn("Bad children-page cache entry, evicting: {}", key, e);
        cache.del(key);
      }
    }
    return page;
  }

  /** Stores a page in the current generation. Use {@link #getOrCompute} for read-through fills. */
  public void put(
      String entityType,
      String parentFqn,
      int limit,
      int offset,
      Include include,
      ResultList<Container> page) {
    if (page != null) {
      writePage(pageKey(new PageRequest(entityType, parentFqn, limit, offset, include)), page);
    }
  }

  private void writePage(String key, ResultList<Container> page) {
    if (key != null && page != null) {
      try {
        cache.set(key, JsonUtils.pojoToJson(page), Duration.ofSeconds(config.entityTtlSeconds));
      } catch (RuntimeException e) {
        LOG.warn("Failed to cache children page: {}", key, e);
      }
    }
  }

  private String pageKey(PageRequest request) {
    String key = null;
    if (request.parentFqn() != null
        && !EntityCacheBypass.isSkipped()
        && cache.available()
        && config.entityTtlSeconds > 0) {
      final String version =
          currentVersion(keys.childrenVersion(request.entityType(), request.parentFqn()));
      if (version != null) {
        key =
            keys.childrenPage(
                request.entityType(),
                request.parentFqn(),
                version,
                request.limit(),
                request.offset(),
                includeTag(request.include()));
      }
    }
    return key;
  }

  /**
   * Compact tag for the page key. Kept short to keep Redis keys readable in {@code MONITOR}
   * and {@code SCAN} output. Three values, fixed: {@code nd} (non-deleted, default),
   * {@code a} (all), {@code d} (deleted-only). Single-letter tags also keep the cache-key
   * "1-2 char" promise documented on {@link CacheKeys#childrenPage}.
   */
  private static String includeTag(Include include) {
    if (include == null) {
      return "nd";
    }
    return switch (include) {
      case ALL -> "a";
      case DELETED -> "d";
      default -> "nd";
    };
  }

  /**
   * Rotate the version stamp for {@code parentFqn} so every page cached under the previous
   * stamp is unreachable. The version outlives the pages so an idle parent can reuse its stamp.
   */
  public void invalidate(String entityType, String parentFqn) {
    if (parentFqn != null && !EntityCacheBypass.isSkipped()) {
      final String key = keys.childrenVersion(entityType, parentFqn);
      try {
        cache.set(key, UUID.randomUUID().toString(), versionTtl());
      } catch (RuntimeException e) {
        LOG.warn("Failed to rotate children-page version: {} {}", entityType, parentFqn, e);
      }
    }
  }

  private Duration versionTtl() {
    return Duration.ofSeconds(Math.max(config.entityTtlSeconds * 4L, 86_400L));
  }

  private String currentVersion(String key) {
    String version = null;
    try {
      version = cache.get(key).orElse(null);
      if (version == null) {
        final String candidate = UUID.randomUUID().toString();
        version =
            cache.setIfAbsent(key, candidate, versionTtl())
                ? candidate
                : cache.get(key).orElse(null);
      }
    } catch (RuntimeException e) {
      LOG.debug("Children-page version unavailable for {}", key, e);
    }
    return version;
  }
}
