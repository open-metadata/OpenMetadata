/*
 *  Copyright 2026 Collate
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
package org.openmetadata.service.aicontext;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.ws.rs.core.SecurityContext;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.type.PersonaContext;
import org.openmetadata.schema.type.PersonaContextDefinition;
import org.openmetadata.schema.type.personaContext.PersonaContextCacheState;
import org.openmetadata.schema.type.personaContext.SearchScope;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheInvalidationPubSub;
import org.openmetadata.service.cache.CacheKeys;
import org.openmetadata.service.cache.CacheProvider;
import org.openmetadata.service.cache.Invalidatable;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.PerRequestContextCleaner;

/** Two-level cache and distributed single-flight coordinator for persona context documents. */
@Slf4j
public class PersonaContextCache implements Invalidatable {
  public static final String CACHE_HEADER = "X-Cache";
  private static final int MAX_CACHEABLE_CHARS = 8_000_000;
  // The local Caffeine entry is a front for the shared Redis copy, so it must not outlive the
  // cluster's view of the document by much. Nothing invalidates when a *referenced* asset changes
  // (a retagged table, an edited KB article), and that drift has no entity to key an invalidation
  // off — this cap is what bounds it, and it also bounds any pub/sub message that gets dropped.
  private static final long LOCAL_TTL_CAP_SECONDS = 60;
  private static final Duration BUILD_LEASE = Duration.ofSeconds(120);
  private static final int POLL_ATTEMPTS = 30;
  private static final long POLL_MILLIS = 500;
  private static final AtomicInteger REFRESH_THREAD_SEQUENCE = new AtomicInteger();
  private static final ThreadPoolExecutor REFRESH_EXECUTOR =
      new ThreadPoolExecutor(
          2,
          2,
          0,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(50),
          runnable -> {
            Thread thread =
                new Thread(
                    runnable,
                    "persona-context-refresh-" + REFRESH_THREAD_SEQUENCE.incrementAndGet());
            thread.setDaemon(true);
            return thread;
          },
          new ThreadPoolExecutor.AbortPolicy());
  private static volatile PersonaContextCache instance;
  // Registered with CacheBundle instead of the instance itself: getInstance() swaps the singleton
  // whenever the cache provider changes, and a registration holding the old object would silently
  // stop invalidating anything. This delegate resolves the current instance on every call.
  private static final Invalidatable INVALIDATOR =
      (type, id, fqn) -> getInstance().invalidate(type, id, fqn);

  private final CacheProvider provider;
  private final CacheKeys keys;
  private final int pollAttempts;
  private final long pollMillis;
  private final String nodeId = UUID.randomUUID().toString();
  private final Cache<String, LocalEntry> local = Caffeine.newBuilder().maximumSize(50).build();
  private final PersonaContextSourceCache sources = new PersonaContextSourceCache();
  private final ConcurrentMap<UUID, GenerationState> generationStates =
      Caffeine.newBuilder().maximumSize(1000).<UUID, GenerationState>build().asMap();

  PersonaContextCache(CacheProvider provider, CacheKeys keys) {
    this(provider, keys, POLL_ATTEMPTS, POLL_MILLIS);
  }

  PersonaContextCache(CacheProvider provider, CacheKeys keys, int pollAttempts, long pollMillis) {
    this.provider = provider;
    this.keys = keys;
    this.pollAttempts = pollAttempts;
    this.pollMillis = pollMillis;
  }

  public static PersonaContextCache getInstance() {
    CacheProvider currentProvider = CacheBundle.getCacheProvider();
    PersonaContextCache current = instance;
    if (current == null || current.provider != currentProvider) {
      synchronized (PersonaContextCache.class) {
        current = instance;
        if (current == null || current.provider != currentProvider) {
          CacheConfig config = CacheBundle.getCacheConfig();
          String namespace = config == null ? "om:prod" : config.redis.keyspace;
          current = new PersonaContextCache(currentProvider, new CacheKeys(namespace));
          instance = current;
        }
      }
    }
    return current;
  }

  /** The {@link Invalidatable} to register with {@code CacheBundle} for this cache. */
  public static Invalidatable invalidator() {
    return INVALIDATOR;
  }

  public SearchScope getSearchScope(Persona persona) {
    return new PersonaContextBuilder(persona).withSourceCache(sources).buildSearchScope();
  }

  public CachedResult get(Persona persona, boolean refresh) {
    if (refresh) {
      sources.invalidate(persona.getId());
    }
    PersonaContextDefinition definition = PersonaContextBuilder.definitionOf(persona);
    String definitionHash = PersonaContextHash.definitionHash(definition);
    String localKey = localKey(persona.getId(), definitionHash);
    int ttlSeconds = PersonaContextBuilder.cacheTtlSeconds(definition);
    Long previousGeneratedAt = null;

    if (!refresh) {
      PersonaContextBuilder.MaterializedPersonaContext localValue = getLocal(localKey);
      if (localValue != null) {
        return new CachedResult(localValue, CacheStatus.HIT);
      }
    }

    boolean redisAvailable = provider.available();
    if (refresh) {
      PersonaContextBuilder.MaterializedPersonaContext previous = getLocal(localKey);
      if (previous == null && redisAvailable) {
        previous = getRedis(persona.getId(), definitionHash);
      }
      if (previous != null && previous.context() != null) {
        previousGeneratedAt = previous.context().getGeneratedAt();
      }
    }
    if (!refresh && redisAvailable) {
      PersonaContextBuilder.MaterializedPersonaContext cached =
          getRedis(persona.getId(), definitionHash);
      if (cached != null) {
        putLocal(localKey, cached, ttlSeconds);
        return new CachedResult(cached, CacheStatus.HIT);
      }
    }

    if (!redisAvailable) {
      PersonaContextBuilder.MaterializedPersonaContext built = build(persona);
      cacheIfEligible(localKey, built, ttlSeconds, false, persona.getId(), definitionHash);
      markFresh(persona);
      return new CachedResult(built, CacheStatus.BYPASS);
    }

    String lockKey = keys.personaContextLock(persona.getId());
    String lockOwner = nodeId + ':' + UUID.randomUUID();
    boolean ownsLock = provider.setIfAbsent(lockKey, lockOwner, BUILD_LEASE);
    if (!ownsLock) {
      PersonaContextBuilder.MaterializedPersonaContext winner =
          waitForWinner(persona.getId(), definitionHash, previousGeneratedAt);
      if (winner != null) {
        putLocal(localKey, winner, ttlSeconds);
        return new CachedResult(winner, refresh ? CacheStatus.BYPASS : CacheStatus.HIT);
      }
      ownsLock = provider.setIfAbsent(lockKey, lockOwner, BUILD_LEASE);
      if (!ownsLock) {
        PersonaContextBuilder.MaterializedPersonaContext built = build(persona);
        cacheIfEligible(localKey, built, ttlSeconds, false, persona.getId(), definitionHash);
        markFresh(persona);
        return new CachedResult(built, CacheStatus.BYPASS);
      }
    }

    try {
      PersonaContextBuilder.MaterializedPersonaContext built = build(persona);
      cacheIfEligible(localKey, built, ttlSeconds, true, persona.getId(), definitionHash);
      markFresh(persona);
      return new CachedResult(built, refresh ? CacheStatus.BYPASS : CacheStatus.MISS);
    } finally {
      if (ownsLock) {
        provider.deleteIfValue(lockKey, lockOwner);
      }
    }
  }

  public void invalidate(Persona persona) {
    if (persona == null || persona.getId() == null) {
      return;
    }
    String definitionHash =
        PersonaContextHash.definitionHash(PersonaContextBuilder.definitionOf(persona));
    invalidate(persona.getId(), definitionHash);
    generationStates.remove(persona.getId());
  }

  public void invalidate(Persona original, Persona updated) {
    if (original == null || original.getId() == null) {
      return;
    }
    sources.invalidate(original.getId());
    String oldHash =
        PersonaContextHash.definitionHash(PersonaContextBuilder.definitionOf(original));
    String newHash = PersonaContextHash.definitionHash(PersonaContextBuilder.definitionOf(updated));
    provider.del(
        keys.personaContextMarkdown(original.getId(), oldHash),
        keys.personaContextJson(original.getId(), oldHash),
        keys.personaContextMarkdown(original.getId(), newHash),
        keys.personaContextJson(original.getId(), newHash));
    local.invalidate(localKey(original.getId(), oldHash));
    local.invalidate(localKey(original.getId(), newHash));
    generationStates.remove(original.getId());
  }

  /**
   * Drop this pod's local copy of a persona's context. Called for a local entity write through
   * {@code CacheBundle.invalidateEntity} and for a remote one through the pub/sub subscriber.
   *
   * <p>Local only, deliberately: the pod that published already wrote the authoritative Redis
   * copy (or deleted it). A peer deleting those keys here would throw away a document that was
   * just rebuilt and make every pod re-run the ES-heavy build.
   */
  @Override
  public void invalidate(String type, UUID id, String fqn) {
    boolean persona =
        Entity.PERSONA.equals(type) || CacheInvalidationPubSub.TYPE_PERSONA_CONTEXT.equals(type);
    if (persona && id != null) {
      invalidateLocal(id);
    }
  }

  public CachedResult refresh(Persona persona) {
    try {
      CachedResult result = get(persona, true);
      markFresh(persona);
      publishRefresh(persona);
      return result;
    } catch (RuntimeException exception) {
      markFailed(persona, exception);
      throw exception;
    }
  }

  public void refreshAsync(Persona persona) {
    if (persona == null || persona.getId() == null) {
      return;
    }
    synchronized (generationStates) {
      GenerationState current = generationStates.get(persona.getId());
      if (current != null && current.state() == PersonaContextCacheState.GENERATING) {
        return;
      }
      generationStates.put(
          persona.getId(), new GenerationState(PersonaContextCacheState.GENERATING, null));
    }
    try {
      REFRESH_EXECUTOR.execute(
          () ->
              PerRequestContextCleaner.runInCleanContext(
                  () -> {
                    try {
                      refresh(persona);
                    } catch (RuntimeException exception) {
                      LOG.warn(
                          "Persona context compilation failed for {}: {}",
                          persona.getFullyQualifiedName(),
                          exception.getMessage());
                    }
                  }));
    } catch (RejectedExecutionException exception) {
      markFailed(persona, exception);
      LOG.warn("Persona context refresh queue is full for {}", persona.getFullyQualifiedName());
    }
  }

  public CacheSnapshot snapshot(Persona persona) {
    PersonaContextDefinition definition = PersonaContextBuilder.definitionOf(persona);
    String definitionHash = PersonaContextHash.definitionHash(definition);
    String localKey = localKey(persona.getId(), definitionHash);
    PersonaContextBuilder.MaterializedPersonaContext value = getLocal(localKey);
    if (value == null && provider.available()) {
      value = getRedis(persona.getId(), definitionHash);
      if (value != null) {
        putLocal(localKey, value, PersonaContextBuilder.cacheTtlSeconds(definition));
      }
    }
    GenerationState generation = generationStates.get(persona.getId());
    if (generation != null && generation.state() == PersonaContextCacheState.GENERATING) {
      return new CacheSnapshot(generation.state(), value, null);
    }
    if (generation != null && generation.state() == PersonaContextCacheState.FAILED) {
      return new CacheSnapshot(generation.state(), value, generation.error());
    }
    return new CacheSnapshot(
        value == null ? PersonaContextCacheState.STALE : PersonaContextCacheState.FRESH,
        value,
        null);
  }

  private void invalidate(UUID personaId, String definitionHash) {
    sources.invalidate(personaId);
    provider.del(
        keys.personaContextMarkdown(personaId, definitionHash),
        keys.personaContextJson(personaId, definitionHash));
    local.invalidate(localKey(personaId, definitionHash));
  }

  /**
   * Drop every local entry for a persona. Peers receiving an invalidation don't know the
   * definition hash the entry is keyed by, so match on the {@code personaId:} prefix.
   */
  private void invalidateLocal(UUID personaId) {
    sources.invalidate(personaId);
    String prefix = personaId + ":";
    local.asMap().keySet().removeIf(key -> key.startsWith(prefix));
    generationStates.remove(personaId);
  }

  /**
   * A refresh rewrites Redis but mutates no entity, so nothing else broadcasts it — without this
   * an admin regenerate is silently a no-op on every pod but the one that served the request.
   */
  private void publishRefresh(Persona persona) {
    if (persona == null || persona.getId() == null) {
      return;
    }
    CacheInvalidationPubSub pubsub = CacheBundle.getCacheInvalidationPubSub();
    if (pubsub != null) {
      pubsub.publish(
          CacheInvalidationPubSub.TYPE_PERSONA_CONTEXT,
          persona.getId(),
          persona.getFullyQualifiedName(),
          "refresh");
    }
  }

  protected PersonaContextBuilder.MaterializedPersonaContext build(Persona persona) {
    return new PersonaContextBuilder(persona).withSourceCache(sources).build();
  }

  public CachedResult getForCaller(
      Persona persona, Authorizer authorizer, SecurityContext securityContext) {
    try {
      CachedResult result =
          new CachedResult(
              new PersonaContextBuilder(persona)
                  .withSourceCache(sources)
                  .withSecurity(authorizer, securityContext)
                  .build(),
              CacheStatus.BYPASS);
      return result;
    } catch (RuntimeException exception) {
      markFailed(persona, exception);
      throw exception;
    }
  }

  private PersonaContextBuilder.MaterializedPersonaContext getLocal(String key) {
    LocalEntry entry = local.getIfPresent(key);
    PersonaContextBuilder.MaterializedPersonaContext result = null;
    if (entry != null) {
      if (entry.expiresAtNanos() > System.nanoTime()) {
        result = entry.value();
      } else {
        local.invalidate(key);
      }
    }
    return result;
  }

  private PersonaContextBuilder.MaterializedPersonaContext getRedis(
      UUID personaId, String definitionHash) {
    List<Optional<String>> values =
        provider.mget(
            List.of(
                keys.personaContextMarkdown(personaId, definitionHash),
                keys.personaContextJson(personaId, definitionHash)));
    if (values.size() != 2 || values.get(0).isEmpty() || values.get(1).isEmpty()) {
      return null;
    }
    try {
      PersonaContext context = JsonUtils.readValue(values.get(1).get(), PersonaContext.class);
      return new PersonaContextBuilder.MaterializedPersonaContext(context, values.get(0).get());
    } catch (RuntimeException exception) {
      LOG.warn("Ignoring invalid cached persona context for {}", personaId, exception);
      return null;
    }
  }

  private PersonaContextBuilder.MaterializedPersonaContext waitForWinner(
      UUID personaId, String definitionHash, Long previousGeneratedAt) {
    for (int attempt = 0; attempt < pollAttempts; attempt++) {
      try {
        TimeUnit.MILLISECONDS.sleep(pollMillis);
      } catch (InterruptedException exception) {
        Thread.currentThread().interrupt();
        break;
      }
      PersonaContextBuilder.MaterializedPersonaContext cached = getRedis(personaId, definitionHash);
      if (cached != null && generatedAfter(cached, previousGeneratedAt)) {
        return cached;
      }
    }
    return null;
  }

  private static boolean generatedAfter(
      PersonaContextBuilder.MaterializedPersonaContext cached, Long previousGeneratedAt) {
    Long generatedAt = cached.context().getGeneratedAt();
    return previousGeneratedAt == null
        || (generatedAt != null && generatedAt > previousGeneratedAt);
  }

  private void cacheIfEligible(
      String localKey,
      PersonaContextBuilder.MaterializedPersonaContext value,
      int ttlSeconds,
      boolean writeRedis,
      UUID personaId,
      String definitionHash) {
    String json = JsonUtils.pojoToJson(value.context());
    if (value.markdown().length() > MAX_CACHEABLE_CHARS || json.length() > MAX_CACHEABLE_CHARS) {
      LOG.warn("Persona context {} exceeds the cache safety limit", personaId);
      return;
    }
    putLocal(localKey, value, ttlSeconds);
    if (writeRedis) {
      Duration ttl = Duration.ofSeconds(ttlSeconds);
      provider.set(keys.personaContextMarkdown(personaId, definitionHash), value.markdown(), ttl);
      provider.set(keys.personaContextJson(personaId, definitionHash), json, ttl);
    }
  }

  private void putLocal(
      String key, PersonaContextBuilder.MaterializedPersonaContext value, int ttlSeconds) {
    local.put(
        key,
        new LocalEntry(value, System.nanoTime() + TimeUnit.SECONDS.toNanos(localTtl(ttlSeconds))));
  }

  /**
   * With Redis up, expiring the local entry costs one {@code mget} of the shared copy, so the cap
   * is cheap insurance against drift the invalidation path cannot see. With Redis down the local
   * entry <em>is</em> the cache — capping there would make every pod re-run the build every minute,
   * so the definition's TTL stands.
   */
  private long localTtl(int ttlSeconds) {
    long ttl = Math.max(1, ttlSeconds);
    return provider.available() ? Math.min(ttl, LOCAL_TTL_CAP_SECONDS) : ttl;
  }

  private void markFresh(Persona persona) {
    if (persona != null && persona.getId() != null) {
      generationStates.remove(persona.getId());
    }
  }

  private void markFailed(Persona persona, RuntimeException exception) {
    if (persona != null && persona.getId() != null) {
      generationStates.put(
          persona.getId(),
          new GenerationState(PersonaContextCacheState.FAILED, nullOrMessage(exception)));
    }
  }

  private static String nullOrMessage(RuntimeException exception) {
    return exception.getMessage() == null
        ? "Persona context compilation failed."
        : exception.getMessage();
  }

  private static String localKey(UUID personaId, String definitionHash) {
    return personaId + ":" + definitionHash;
  }

  public enum CacheStatus {
    HIT,
    MISS,
    BYPASS
  }

  public record CachedResult(
      PersonaContextBuilder.MaterializedPersonaContext value, CacheStatus status) {}

  public record CacheSnapshot(
      PersonaContextCacheState state,
      PersonaContextBuilder.MaterializedPersonaContext value,
      String error) {}

  private record LocalEntry(
      PersonaContextBuilder.MaterializedPersonaContext value, long expiresAtNanos) {}

  private record GenerationState(PersonaContextCacheState state, String error) {}
}
