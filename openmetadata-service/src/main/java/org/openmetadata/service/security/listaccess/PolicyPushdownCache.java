package org.openmetadata.service.security.listaccess;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.ServiceAttributeResolver;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectCache.PolicyStamp;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Shared bounded cache of compiled policy pushdown plans across SQL listings, Elasticsearch,
 * OpenSearch, and Fuseki/Jena.
 *
 * <p>Every entry is keyed by every input policy compilation reads: service-attribute generation,
 * policy generation, team-membership generation (for non-SQL engines), caller id, sorted
 * roles/domains/teams, and active impersonation principal. Each entry's expiry and revision are
 * also bounded by the source {@link SubjectCache} policy entry and {@link TeamPolicySnapshot} it
 * was compiled from, so a plan compiled just before a source entry expires never extends the {@link
 * SubjectCache#POLICIES_TTL} revocation window.
 */
public final class PolicyPushdownCache {
  private static volatile Ticker ticker = Ticker.systemTicker();
  private static volatile Cache<CacheKey, TimedEntry> CACHE =
      buildCache(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES, ticker);

  private record CacheKey(String scope, String subjectKey) {}

  private record TimedEntry(
      Object value, long userPolicyRevision, long teamSnapshotRevision, long expiresAtNanos) {}

  private PolicyPushdownCache() {}

  public static void resize(int maxEntries) {
    CACHE = buildCache(maxEntries, ticker);
  }

  public static void invalidateAll() {
    CACHE.invalidateAll();
  }

  static void resetForTest(int maxEntries, Ticker activeTicker) {
    ticker = activeTicker;
    CACHE = buildCache(maxEntries, activeTicker);
  }

  /**
   * Returns a cached pushdown artifact for {@code scope} and {@code subjectContext}, computing and
   * storing non-null values on miss. Callers without a persisted user id bypass the cache.
   */
  public static <T> T get(String scope, SubjectContext subjectContext, Supplier<T> loader) {
    return get(scope, subjectContext, true, loader);
  }

  /**
   * Returns a cached SQL pushdown artifact. SQL resolves team membership via {@code
   * entity_relationship} subqueries at execution time, so it omits {@link
   * SubjectCache#membershipGeneration()} from the key and avoids invalidation when other users join
   * or leave teams.
   */
  public static <T> T getForSql(String scope, SubjectContext subjectContext, Supplier<T> loader) {
    return get(scope, subjectContext, false, loader);
  }

  @SuppressWarnings("unchecked")
  private static <T> T get(
      String scope,
      SubjectContext subjectContext,
      boolean includeMembershipGeneration,
      Supplier<T> loader) {
    T result;
    if (subjectContext == null
        || subjectContext.user() == null
        || subjectContext.user().getId() == null) {
      result = loader.get();
    } else {
      String userName = subjectContext.user().getName();
      String keyString =
          includeMembershipGeneration ? subjectKey(subjectContext) : sqlSubjectKey(subjectContext);
      CacheKey key = new CacheKey(scope, keyString);
      Cache<CacheKey, TimedEntry> current = CACHE;
      TimedEntry cached = current.getIfPresent(key);
      if (cached != null && isStillFresh(cached, userName)) {
        result = (T) cached.value();
      } else {
        result = loadAndStore(current, key, userName, includeMembershipGeneration, loader);
      }
    }
    return result;
  }

  private static <T> T loadAndStore(
      Cache<CacheKey, TimedEntry> cache,
      CacheKey key,
      String userName,
      boolean includeMembershipGeneration,
      Supplier<T> loader) {
    long startedAt = ticker.read();
    long serviceGenBefore = ServiceAttributeResolver.generation();
    long policyGenBefore = SubjectCache.policyGeneration();
    long memberGenBefore = SubjectCache.membershipGeneration();
    long userShardGenBefore = SubjectCache.userPolicyShardGeneration(userName);
    long policyLoadRevBefore = SubjectCache.policyLoadRevision();
    long teamSnapshotRevBefore = TeamPolicySnapshot.snapshotRevision();
    PolicyStamp userBefore = SubjectCache.cachedPolicyStamp(userName);
    PolicyStamp teamBefore = TeamPolicySnapshot.cachedSnapshotStamp();

    T result = loader.get();
    if (result != null) {
      PolicyStamp userAfter = SubjectCache.cachedPolicyStamp(userName);
      PolicyStamp teamAfter = TeamPolicySnapshot.cachedSnapshotStamp();
      boolean userStable =
          userShardGenBefore == SubjectCache.userPolicyShardGeneration(userName)
              && (userBefore.revision() >= 0
                  ? userBefore.revision() == userAfter.revision()
                  : userAfter.revision() < 0
                      && policyLoadRevBefore == SubjectCache.policyLoadRevision());
      boolean teamStable =
          teamBefore.revision() >= 0
              ? teamBefore.revision() == teamAfter.revision()
              : teamAfter.revision() < 0
                  && teamSnapshotRevBefore == TeamPolicySnapshot.snapshotRevision();
      boolean sourcesStable =
          serviceGenBefore == ServiceAttributeResolver.generation()
              && policyGenBefore == SubjectCache.policyGeneration()
              && (!includeMembershipGeneration
                  || memberGenBefore == SubjectCache.membershipGeneration())
              && userStable
              && teamStable;
      if (sourcesStable) {
        long maxExpires = startedAt + SubjectCache.POLICIES_TTL.toNanos();
        long expiresAt =
            Math.min(maxExpires, Math.min(userAfter.expiresAtNanos(), teamAfter.expiresAtNanos()));
        if (expiresAt > ticker.read()) {
          cache.put(
              key, new TimedEntry(result, userAfter.revision(), teamAfter.revision(), expiresAt));
        }
      }
    }
    return result;
  }

  private static boolean isStillFresh(TimedEntry entry, String userName) {
    boolean userFresh =
        entry.userPolicyRevision() < 0
            || SubjectCache.cachedPolicyStamp(userName).revision() == entry.userPolicyRevision();
    boolean teamFresh =
        entry.teamSnapshotRevision() < 0
            || TeamPolicySnapshot.cachedSnapshotStamp().revision() == entry.teamSnapshotRevision();
    return userFresh && teamFresh && ticker.read() < entry.expiresAtNanos();
  }

  /**
   * Canonical subject-side cache key covering every input read by {@link RowFilterCompiler} and
   * {@link ConditionTranslator} for cross-resource pushdowns (Search, Fuseki).
   */
  public static String subjectKey(SubjectContext subjectContext) {
    return buildKey(subjectContext, true);
  }

  /** Subject-side cache key for SQL listings, omitting global team-membership generation. */
  public static String sqlSubjectKey(SubjectContext subjectContext) {
    return buildKey(subjectContext, false);
  }

  private static String buildKey(
      SubjectContext subjectContext, boolean includeMembershipGeneration) {
    String impersonatedBy = ImpersonationContext.getImpersonatedBy();
    String impersonationSuffix =
        impersonatedBy == null || impersonatedBy.isEmpty() ? "" : ":" + impersonatedBy;
    String membershipPart =
        includeMembershipGeneration ? ":" + SubjectCache.membershipGeneration() : "";
    return ServiceAttributeResolver.generation()
        + ":"
        + SubjectCache.policyGeneration()
        + membershipPart
        + ":"
        + subjectContext.user().getId()
        + ":"
        + sortedIds(subjectContext.user().getRoles())
        + ":"
        + sortedDomainRefs(subjectContext.user().getDomains())
        + ":"
        + sortedIds(subjectContext.user().getTeams())
        + impersonationSuffix;
  }

  private static Cache<CacheKey, TimedEntry> buildCache(int maxEntries, Ticker activeTicker) {
    return Caffeine.newBuilder()
        .maximumSize(Math.max(1, maxEntries))
        .ticker(activeTicker)
        .expireAfter(
            new Expiry<CacheKey, TimedEntry>() {
              @Override
              public long expireAfterCreate(CacheKey key, TimedEntry entry, long currentTime) {
                return Math.max(0L, entry.expiresAtNanos() - currentTime);
              }

              @Override
              public long expireAfterUpdate(
                  CacheKey key, TimedEntry entry, long currentTime, long currentDuration) {
                return Math.max(0L, entry.expiresAtNanos() - currentTime);
              }

              @Override
              public long expireAfterRead(
                  CacheKey key, TimedEntry entry, long currentTime, long currentDuration) {
                return currentDuration;
              }
            })
        .build();
  }

  private static String sortedIds(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(reference -> reference.getId().toString())
        .sorted()
        .collect(Collectors.joining(","));
  }

  /**
   * Includes both domain id and FQN so renaming a domain while preserving its UUID invalidates
   * cached SQL/Search plans that embed the domain's FQN hash or prefix.
   */
  private static String sortedDomainRefs(List<EntityReference> domains) {
    return listOrEmpty(domains).stream()
        .map(
            domain -> {
              String id = domain.getId() == null ? "" : domain.getId().toString();
              String fqn = domain.getFullyQualifiedName();
              return fqn == null || fqn.isEmpty() ? id : id + "@" + fqn;
            })
        .sorted()
        .collect(Collectors.joining(","));
  }
}
