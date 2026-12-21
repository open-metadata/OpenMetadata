package org.openmetadata.service.cache;

import com.codahale.metrics.health.HealthCheck;
import io.dropwizard.core.ConfiguredBundle;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.core.setup.Environment;
import io.dropwizard.lifecycle.Managed;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.config.source.SettingsChangeWatcher;
import org.openmetadata.service.search.lineage.RedisLineageGraphCache;
import org.openmetadata.service.security.credentials.Credentials;
import org.openmetadata.service.security.policyevaluator.SubjectCache;

@Slf4j
public class CacheBundle implements ConfiguredBundle<OpenMetadataApplicationConfig> {

  private static CacheBundle instance;
  private static CacheProvider cacheProvider;
  private static CachedEntityDao cachedEntityDao;
  private static CachedRelationshipDao cachedRelationshipDao;
  private static CachedTagUsageDao cachedTagUsageDao;
  private static CachedReadBundle cachedReadBundle;
  private static AncestorsCache ancestorsCache;
  private static ChildrenPageCache childrenPageCache;
  private static CachedSearchLayer cachedSearchLayer;
  private static CachedLineage cachedLineage;
  private static NotFoundCache notFoundCache;
  private static CacheInvalidationPubSub cacheInvalidationPubSub;
  private static CacheConfig cacheConfig;
  // Registry of cache layers that implement Invalidatable. Both the pub-sub handler (remote pod
  // writes) and CacheBundle.invalidateEntity (local mutations) iterate this list and fan out a
  // single (type, id, fqn) tuple to every registered layer. New cache layers should call
  // registerInvalidatable() in their owner — typically here in run(), right after construction.
  private static final java.util.List<Invalidatable> INVALIDATABLES =
      new java.util.concurrent.CopyOnWriteArrayList<>();

  public CacheBundle() {
    instance = this;
  }

  public static CacheBundle getInstance() {
    return instance;
  }

  @Override
  public void initialize(Bootstrap<?> bootstrap) {}

  @Override
  public void run(OpenMetadataApplicationConfig configuration, Environment environment) {
    cacheConfig = configuration.getCacheConfig();

    LOG.info("CacheBundle.run() called with cacheConfig: {}", cacheConfig);

    // Authorization caches live in every JVM whatever the cache provider is, so a local policy,
    // role or team write must drop them even when no Redis layer exists.
    registerInvalidatable(SubjectCache.invalidator());

    if (cacheConfig == null || cacheConfig.provider == CacheConfig.Provider.none) {
      LOG.info("Cache is disabled. Using NoopCacheProvider.");
      cacheProvider = new NoopCacheProvider();
      return;
    }

    try {
      LOG.info("Initializing cache with provider: {}", cacheConfig.provider);

      CacheMetrics.initialize(Metrics.globalRegistry);

      switch (cacheConfig.provider) {
        case redis:
          cacheProvider = new RedisCacheProvider(cacheConfig);
          break;
        default:
          LOG.warn("Unknown cache provider: {}. Using NoopCacheProvider.", cacheConfig.provider);
          cacheProvider = new NoopCacheProvider();
          return;
      }

      CacheKeys keys = new CacheKeys(cacheConfig.redis.keyspace);
      cachedEntityDao = new CachedEntityDao(cacheProvider, keys, cacheConfig);
      cachedRelationshipDao =
          new CachedRelationshipDao(Entity.getCollectionDAO(), cacheProvider, keys, cacheConfig);
      cachedTagUsageDao =
          new CachedTagUsageDao(Entity.getCollectionDAO(), cacheProvider, keys, cacheConfig);
      cachedReadBundle = new CachedReadBundle(cacheProvider, keys, cacheConfig);
      ancestorsCache = new AncestorsCache(cacheProvider, keys, cacheConfig);
      childrenPageCache = new ChildrenPageCache(cacheProvider, keys, cacheConfig);
      cachedSearchLayer = new CachedSearchLayer(cacheProvider, keys, cacheConfig);
      cachedLineage = new CachedLineage(cacheProvider, keys, cacheConfig);
      notFoundCache = new NotFoundCache(cacheProvider, keys, cacheConfig);
      registerRedisInvalidatables();
      cacheInvalidationPubSub = new CacheInvalidationPubSub(cacheConfig);
      // Messages sent while this pod was not subscribed are lost, so it drops what a missed
      // user-context signal would have (e.g. a domain delete); policies expire on their own TTL.
      cacheInvalidationPubSub.setResubscribedHandler(SubjectCache::invalidateAllUserContexts);
      cacheInvalidationPubSub.setHandler(
          msg -> {
            try {
              // Out-of-band signal: a session was revoked or a user deleted on another pod, drop
              // the WebSocket connections this pod is holding for it. Encoded as type=session,
              // op=revoke, id=<userId>, fqn=<sessionId> or none, so it rides the existing channel
              // without needing a second subscriber.
              if (CacheInvalidationPubSub.TYPE_SESSION.equals(msg.type())
                  && CacheInvalidationPubSub.OP_REVOKE.equals(msg.op())
                  && msg.id() != null) {
                org.openmetadata.service.socket.WebSocketManager wsManager =
                    org.openmetadata.service.socket.WebSocketManager.getInstance();
                if (wsManager != null) {
                  if (msg.fqn() != null) {
                    wsManager.disconnectForSession(msg.id(), msg.fqn());
                  } else {
                    wsManager.disconnectAllForUser(msg.id());
                  }
                }
                return;
              }
              // A setting changed on another server: check the stored settings now rather than at
              // the next poll. No entity changed, so no entity cache is touched.
              if (CacheInvalidationPubSub.TYPE_SETTINGS.equals(msg.type())) {
                SettingsChangeWatcher.requestImmediatePoll();
                return;
              }
              // A credential changed on another server: nudge the verifier, no entity cache is
              // touched.
              if (CacheInvalidationPubSub.TYPE_CREDENTIAL.equals(msg.type())) {
                Credentials.nudgeFromPeer(msg.fqn());
                return;
              }
              // Non-entity signals ride this channel too (persona context rebuilds and team
              // membership bumps mutate no entity row directly). Evicting entity caches for them
              // would bump a write epoch and force a needless reload of an entity that did not
              // change.
              if (!CacheInvalidationPubSub.isSignal(msg.type())) {
                org.openmetadata.service.jdbi3.EntityRepository.onRemoteCacheInvalidate(
                    msg.type(), msg.id(), msg.fqn());
                if (msg.id() != null && cachedReadBundle != null) {
                  cachedReadBundle.invalidate(msg.type(), msg.id());
                }
              }
              // Fan invalidation out to every Invalidatable registered with the bundle. This is
              // the path new cache layers should plug into — implement Invalidatable, call
              // registerInvalidatable, and the remote-pod invalidation Just Works.
              for (Invalidatable layer : INVALIDATABLES) {
                try {
                  layer.invalidate(msg.type(), msg.id(), msg.fqn());
                } catch (Exception ex) {
                  LOG.debug("Invalidatable {} failed for {}", layer, msg, ex);
                }
              }
              // Container-only derived caches: ancestors keyed by descendant FQN, children-page
              // keyed by parent FQN. Other entity types don't have these caches today, so this
              // gate keeps unrelated invalidations from doing redundant Redis work on every
              // table / dashboard / user write.
              if (msg.fqn() != null
                  && org.openmetadata.service.Entity.CONTAINER.equals(msg.type())) {
                if (ancestorsCache != null) {
                  ancestorsCache.invalidate(msg.type(), msg.fqn());
                }
                if (childrenPageCache != null) {
                  // Two children-page caches need rotation:
                  //   1. The parent's — the parent's child list changed (this row was added,
                  //      renamed, or removed under it).
                  //   2. The container's own — if the changed container is itself a parent
                  //      (typical for buckets/folders), its /children pages cached on this
                  //      pod must be invalidated too. Otherwise a delete on the writer leaves
                  //      readers serving 200 with the old child list until the page TTL.
                  childrenPageCache.invalidate(msg.type(), msg.fqn());
                  String parentFqn =
                      org.openmetadata.service.util.FullyQualifiedName.getParentFQN(msg.fqn());
                  if (parentFqn != null) {
                    childrenPageCache.invalidate(msg.type(), parentFqn);
                  }
                }
              }
            } catch (Exception e) {
              LOG.debug("Remote invalidation handler failed for {}", msg, e);
            }
          });
      cacheInvalidationPubSub.start();

      environment.lifecycle().manage(new CacheLifecycleManager());
      environment.healthChecks().register("cache", new CacheHealthCheck());

      LOG.info("Cache bundle initialized successfully");

    } catch (Exception e) {
      LOG.error("Failed to initialize cache bundle", e);
      cacheProvider = new NoopCacheProvider();
    }
  }

  public static CacheProvider getCacheProvider() {
    return cacheProvider != null ? cacheProvider : new NoopCacheProvider();
  }

  public static CachedEntityDao getCachedEntityDao() {
    return cachedEntityDao;
  }

  public static CachedRelationshipDao getCachedRelationshipDao() {
    return cachedRelationshipDao;
  }

  public static CachedTagUsageDao getCachedTagUsageDao() {
    return cachedTagUsageDao;
  }

  public static CachedReadBundle getCachedReadBundle() {
    return cachedReadBundle;
  }

  public static AncestorsCache getAncestorsCache() {
    return ancestorsCache;
  }

  public static ChildrenPageCache getChildrenPageCache() {
    return childrenPageCache;
  }

  public static CachedSearchLayer getCachedSearchLayer() {
    return cachedSearchLayer;
  }

  public static CachedLineage getCachedLineage() {
    return cachedLineage;
  }

  public static NotFoundCache getNotFoundCache() {
    return notFoundCache;
  }

  /**
   * Register an {@link Invalidatable} cache layer with the bundle. Both the pub-sub handler
   * (remote pod writes) and {@link #invalidateEntity} (local mutations) iterate registered
   * layers and call {@code invalidate(type, id, fqn)} on each. Idempotent — safe to call
   * multiple times for the same instance.
   */
  static void registerRedisInvalidatables() {
    // Register all cache layers that participate in entity-write invalidation when Redis is on.
    // Layers with type/fqn-keyed semantics (CachedReadBundle, AncestorsCache, etc.) keep
    // their existing wiring for now — see .context/cache-improvements-design.md P1.3 for
    // the full audit and the planned migration of those layers to the registry.
    registerInvalidatable(cachedLineage);
    registerInvalidatable(RedisLineageGraphCache.invalidator());
    registerInvalidatable(notFoundCache);
    // The email->username mapping decides which principal a request runs as, so it has to drop
    // on a user write made by any replica, not just this one.
    registerInvalidatable(org.openmetadata.service.security.JwtFilter.emailIdentityInvalidator());
    // Per-JVM caches behind Ask Collate's persona context. Both are keyed by data a peer's write
    // changes, so without this a persona edit, a context regenerate, or a persona assignment is
    // visible on the writing pod only, for up to that cache's TTL.
    registerInvalidatable(org.openmetadata.service.aicontext.PersonaContextCache.invalidator());
    // Resolves service tags/names/types/environments into the ids that the search-side service
    // policy conditions compile into their query. A peer tagging a service has to drop this here
    // too, or a Deny keyed on that tag keeps letting the service's assets through on this pod.
    registerInvalidatable(
        org.openmetadata.service.security.policyevaluator.ServiceAttributeResolver.invalidator());
  }

  public static void registerInvalidatable(Invalidatable layer) {
    if (layer != null && !INVALIDATABLES.contains(layer)) {
      INVALIDATABLES.add(layer);
    }
  }

  /**
   * Fan an entity-write invalidation out to every registered {@link Invalidatable}. Today
   * this is invoked from {@code EntityRepository.invalidateCacheForEntity(type, id, fqn)}
   * (the static helper called from {@code postCreate} and other mutation paths), from the
   * pub-sub handler above when a remote pod publishes a write, and from the admin
   * {@code POST /system/cache/invalidate} endpoint.
   *
   * <p>Entity creates call this directly, while update, delete, and restore paths reach it through
   * the repository's mutation cache invalidation. New mutation paths must do the same so registered
   * layers such as the negative cache cannot outlive a successful write.
   *
   * <p>No-op if no layers are registered (cache disabled or none registered yet).
   */
  public static void invalidateEntity(String type, java.util.UUID id, String fqn) {
    for (Invalidatable layer : INVALIDATABLES) {
      try {
        layer.invalidate(type, id, fqn);
      } catch (Exception e) {
        LOG.debug("Invalidatable {} failed for type={} id={} fqn={}", layer, type, id, fqn, e);
      }
    }
  }

  public static CacheInvalidationPubSub getCacheInvalidationPubSub() {
    return cacheInvalidationPubSub;
  }

  public static CacheConfig getCacheConfig() {
    return cacheConfig;
  }

  private static class CacheLifecycleManager implements Managed {
    @Override
    public void start() {
      LOG.debug("Cache lifecycle started");
    }

    @Override
    public void stop() {
      try {
        if (cacheInvalidationPubSub != null) {
          cacheInvalidationPubSub.stop();
        }
        if (cacheProvider != null) {
          cacheProvider.close();
        }
        LOG.info("Cache provider closed successfully");
      } catch (Exception e) {
        LOG.error("Error closing cache provider", e);
      }
    }
  }

  private static class CacheHealthCheck extends HealthCheck {
    @Override
    protected Result check() {
      try {
        if (cacheProvider == null) {
          return Result.unhealthy("Cache provider not initialized");
        }

        if (!cacheProvider.available()) {
          return Result.unhealthy("Cache provider not available");
        }

        String testKey = "health:check:" + System.currentTimeMillis();
        cacheProvider.set(testKey, "test", java.time.Duration.ofSeconds(5));
        var result = cacheProvider.get(testKey);
        cacheProvider.del(testKey);

        if (result.isPresent() && "test".equals(result.get())) {
          return Result.healthy("Cache is responding");
        } else {
          return Result.unhealthy("Cache read/write test failed");
        }
      } catch (Exception e) {
        return Result.unhealthy("Cache health check failed: " + e.getMessage());
      }
    }
  }
}
