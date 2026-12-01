package org.openmetadata.service.security.listaccess;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.ServiceAttributeResolver;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Shared bounded cache of compiled policy pushdown plans across SQL listings, Elasticsearch,
 * OpenSearch, and Fuseki/Jena.
 *
 * <p>Every entry is keyed by every input policy compilation reads: service-attribute generation,
 * policy generation, team-membership generation, caller id, sorted roles/domains/teams, and active
 * impersonation principal. Entries also expire with {@link SubjectCache#POLICIES_TTL} so
 * cross-pod updates remain bounded.
 */
public final class PolicyPushdownCache {
  private static volatile Cache<CacheKey, Object> CACHE =
      buildCache(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);

  private record CacheKey(String scope, String subjectKey) {}

  private PolicyPushdownCache() {}

  public static void resize(int maxEntries) {
    CACHE = buildCache(maxEntries);
  }

  public static void invalidateAll() {
    CACHE.invalidateAll();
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
      String keyString =
          includeMembershipGeneration ? subjectKey(subjectContext) : sqlSubjectKey(subjectContext);
      CacheKey key = new CacheKey(scope, keyString);
      Cache<CacheKey, Object> current = CACHE;
      Object cached = current.getIfPresent(key);
      if (cached != null) {
        result = (T) cached;
      } else {
        result = loader.get();
        if (result != null) {
          current.put(key, result);
        }
      }
    }
    return result;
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
        + sortedIds(subjectContext.user().getDomains())
        + ":"
        + sortedIds(subjectContext.user().getTeams())
        + impersonationSuffix;
  }

  private static Cache<CacheKey, Object> buildCache(int maxEntries) {
    return Caffeine.newBuilder()
        .maximumSize(Math.max(1, maxEntries))
        .expireAfterWrite(SubjectCache.POLICIES_TTL)
        .build();
  }

  private static String sortedIds(List<EntityReference> references) {
    return listOrEmpty(references).stream()
        .map(reference -> reference.getId().toString())
        .sorted()
        .collect(Collectors.joining(","));
  }
}
