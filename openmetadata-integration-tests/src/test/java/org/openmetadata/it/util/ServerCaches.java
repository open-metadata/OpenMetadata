package org.openmetadata.it.util;

import java.util.UUID;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CachedReadBundle;
import org.openmetadata.service.cache.CachedRelationshipDao;
import org.openmetadata.service.jdbi3.EntityRepository;

/**
 * Drops a test's own entity from the server's caches, so its next request reads the entity from
 * the database: the one cache write an IT may make (R2a, R2c in {@code .claude/rules/java-it.md}).
 */
public final class ServerCaches {
  private ServerCaches() {}

  /** Evicts the entity, its read bundle and, with the Redis cache on, its cached owners. */
  public static void evict(final String entityType, final UUID id, final String fqn) {
    EntityRepository.invalidateCacheForEntity(entityType, id, fqn);
    final CachedReadBundle bundles = CacheBundle.getCachedReadBundle();
    if (bundles != null) {
      bundles.invalidate(entityType, id);
    }
    final CachedRelationshipDao relations = CacheBundle.getCachedRelationshipDao();
    if (relations != null) {
      relations.invalidateOwners(entityType, id);
    }
  }
}
