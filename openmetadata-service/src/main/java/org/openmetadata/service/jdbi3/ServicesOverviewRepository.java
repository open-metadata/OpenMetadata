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
package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.services.ServiceHealth;
import org.openmetadata.schema.api.services.ServiceSummary;
import org.openmetadata.schema.api.services.ServicesOverview;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.util.EntityUtil;

/**
 * Serves {@code GET /v1/services/overview}: counts across every service entity type plus one
 * globally name-sorted page merged across them.
 *
 * <p>Two design points are load-bearing rather than incidental:
 *
 * <ul>
 *   <li><b>Never returns entities.</b> It projects to {@link ServiceSummary}, which has no {@code
 *       connection} property. It also deliberately does not go through {@code ServiceEntityResource},
 *       whose list path unconditionally decrypts and masks every row's connection config. So no
 *       secret material is ever touched to serve this view.
 *   <li><b>Reads keys, then hydrates only the page.</b> Each entity type contributes an index-only
 *       {@code (name, id)} scan; those are merged and sliced, and only the surviving page is
 *       deserialized from {@code json}. The number of rows deserialized is therefore bounded by
 *       {@code limit} regardless of how many services exist, except for a type whose access the
 *       caller's scope cannot decide in SQL: its candidates, up to {@link
 *       ServicesOverviewRequest#MAX_WINDOW}, are loaded for the per-row check, and a type with more
 *       is left out of the response.
 * </ul>
 */
@Slf4j
public class ServicesOverviewRepository {
  /**
   * Only the fields the summary exposes. Notably not {@code pipelines}, which {@code
   * ServiceEntityRepository.setFieldsInBulk} would resolve with two extra queries for data this view
   * does not render.
   */
  private static final String SUMMARY_FIELDS = "owners,tags";

  /** The summary's fields (owners, tags) are ViewBasic fields, as on each service's own GET. */
  public static final List<MetadataOperation> VIEW_OPERATIONS =
      List.of(MetadataOperation.VIEW_BASIC);

  /**
   * How many candidates of a type whose rows are checked one by one may be checked. A type with more
   * is left out of the response: a count over a truncated candidate set would look exact and be
   * wrong. Equal to {@link ServicesOverviewRequest#MAX_WINDOW} outside tests.
   */
  private static volatile int rowCheckWindow = ServicesOverviewRequest.MAX_WINDOW;

  private final ServiceHealthProvider healthProvider;
  private final ViewPermissionFilter viewPermissionFilter;

  public ServicesOverviewRepository(ServiceHealthProvider healthProvider, Authorizer authorizer) {
    this.healthProvider = healthProvider;
    this.viewPermissionFilter = new ViewPermissionFilter(authorizer);
  }

  /**
   * Sets how many candidates a row-checked type may have, so a test can exceed it without thousands
   * of services. Returns the previous value, for the test to restore.
   */
  public static int setRowCheckWindowForTesting(int window) {
    int previous = rowCheckWindow;
    rowCheckWindow = window;
    return previous;
  }

  /**
   * The overview of {@code requested}'s service types, each read within the caller's {@code scopes},
   * which the resource resolved when it decided which types the caller may list.
   */
  public ServicesOverview getOverview(
      SecurityContext securityContext,
      ServicesOverviewRequest requested,
      Map<String, CallerScope> scopes) {
    Map<String, TypeAccess> access = accessByType(securityContext, requested, scopes);
    ServicesOverviewRequest r = requested.restrictedTo(access.keySet());
    OverviewCaller caller = new OverviewCaller(securityContext, access);
    Map<String, Map<String, Integer>> byConnector = countsByConnector(caller, r);
    Map<String, Integer> counts = sumInner(byConnector);
    assertHealthFilterIsSatisfiable(counts, r);
    boolean universeResolvable = isUniverseResolvable(counts, r);
    // Scanned once and threaded through: both the health tally and the per-service health map are
    // derived from the same universe-wide key scan, and that scan is one index read per service
    // entity type. Deriving them independently ran it twice on every request that asks for health
    // — which the Connections page does on every load.
    Map<String, List<TypedKey>> universeKeys =
        r.includeHealth() && universeResolvable ? universeKeys(caller, r) : Map.of();
    Map<UUID, ServiceHealth> universeHealth = universeHealth(universeKeys);
    Map<String, Map<String, Integer>> byHealth = countsByHealth(universeKeys, universeHealth);
    List<TypedKey> keys = listKeys(caller, r);
    List<TypedKey> page = slice(keys, r.offset(), r.limit());
    List<ServiceSummary> data = hydrate(page, pageHealth(r, page, universeHealth), r);
    int listTotal = listTotal(counts, byConnector, keys, r);
    logOverview(r, counts, keys.size(), data.size());
    return new ServicesOverview()
        .withCounts(counts)
        .withServiceTypeCounts(byConnector)
        .withHealthCounts(byHealth)
        .withTotal(sum(counts))
        .withData(data)
        .withPaging(new Paging().withOffset(r.offset()).withLimit(r.limit()).withTotal(listTotal));
  }

  /** A merged-page key. {@code name}/{@code id} mirror the DB's {@code ORDER BY name, id}. */
  record TypedKey(String entityType, String name, UUID id) {}

  private record OverviewCaller(SecurityContext securityContext, Map<String, TypeAccess> access) {
    TypeAccess of(String entityType) {
      return access.get(entityType);
    }
  }

  /**
   * The services of one type the caller may read. The caller's compiled scope narrows every query of
   * the type, as on the type's own list endpoint
   * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies). Where SQL
   * cannot decide every row (e.g. a domain condition on a type with no declared row storage), {@code
   * readableKeys} holds the rows that passed the per-row check, with each one's connector, and the
   * type is counted and listed from them.
   */
  private record TypeAccess(
      CallerScope scope, List<TypedKey> readableKeys, Map<UUID, String> serviceTypeById) {
    static TypeAccess decidedInSql(CallerScope scope) {
      return new TypeAccess(scope, null, null);
    }

    boolean isDecidedInSql() {
      return readableKeys == null;
    }

    Map<String, Integer> connectorCounts() {
      Map<String, Integer> counts = new LinkedHashMap<>();
      serviceTypeById.values().forEach(type -> counts.merge(type, 1, Integer::sum));
      return counts;
    }

    /** The readable keys of the listed connectors, or of every connector when none is selected. */
    List<TypedKey> listedKeys(Set<String> serviceTypes) {
      return nullOrEmpty(serviceTypes)
          ? readableKeys
          : readableKeys.stream()
              .filter(key -> serviceTypes.contains(serviceTypeById.get(key.id())))
              .toList();
    }
  }

  // ---------------------------------------------------------------- access

  private Map<String, TypeAccess> accessByType(
      SecurityContext securityContext,
      ServicesOverviewRequest r,
      Map<String, CallerScope> scopes) {
    Map<String, TypeAccess> access = new LinkedHashMap<>();
    for (String entityType : r.entityTypes()) {
      typeAccess(securityContext, r, entityType, scopes.get(entityType))
          .ifPresent(typeAccess -> access.put(entityType, typeAccess));
    }
    return access;
  }

  private Optional<TypeAccess> typeAccess(
      SecurityContext securityContext,
      ServicesOverviewRequest r,
      String entityType,
      CallerScope scope) {
    return scope.exact()
        ? Optional.of(TypeAccess.decidedInSql(scope))
        : rowCheckedAccess(securityContext, r, entityType, scope);
  }

  /**
   * Checks each candidate row as the service's own GET checks it. A type with more candidates than
   * the row-check window is left out entirely, counts included, rather than counted from part of
   * its rows.
   */
  private Optional<TypeAccess> rowCheckedAccess(
      SecurityContext securityContext,
      ServicesOverviewRequest r,
      String entityType,
      CallerScope scope) {
    int window = rowCheckWindow;
    ListFilter filter = scopedFilter(securityContext, r, entityType, scope);
    List<TypedKey> candidates = scanKeys(entityType, filter, window + 1, true);
    Optional<TypeAccess> access = Optional.empty();
    if (candidates.size() > window) {
      LOG.warn(
          "services overview: leaving out {}, whose more than {} candidates are each checked for "
              + "this caller; narrow the request with q or domain",
          entityType,
          window);
    } else {
      access = Optional.of(checkedAccess(securityContext, entityType, scope, candidates));
    }
    return access;
  }

  private TypeAccess checkedAccess(
      SecurityContext securityContext,
      String entityType,
      CallerScope scope,
      List<TypedKey> candidates) {
    Map<UUID, EntityInterface<?>> readable = readableRows(securityContext, entityType, candidates);
    Map<UUID, String> serviceTypeById = new HashMap<>();
    readable.values().forEach(row -> serviceTypeById.put(row.getId(), serviceTypeOf(row)));
    List<TypedKey> readableKeys =
        candidates.stream().filter(key -> readable.containsKey(key.id())).toList();
    return new TypeAccess(scope, readableKeys, serviceTypeById);
  }

  @SuppressWarnings("unchecked")
  private Map<UUID, EntityInterface<?>> readableRows(
      SecurityContext securityContext, String entityType, List<TypedKey> candidates) {
    EntityRepository<EntityInterface<?>> repository =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(entityType);
    Map<UUID, EntityInterface<?>> readable = new HashMap<>();
    viewPermissionFilter
        .retainPermittedIds(
            securityContext,
            entityType,
            repository,
            candidates.stream().map(TypedKey::id).toList(),
            VIEW_OPERATIONS)
        .forEach(row -> readable.put(row.getId(), row));
    return readable;
  }

  // ---------------------------------------------------------------- counts

  private Map<String, Map<String, Integer>> countsByConnector(
      OverviewCaller caller, ServicesOverviewRequest r) {
    Map<String, Map<String, Integer>> result = new LinkedHashMap<>();
    for (String entityType : r.entityTypes()) {
      TypeAccess access = caller.of(entityType);
      result.put(
          entityType,
          access.isDecidedInSql()
              ? connectorCounts(caller, r, entityType)
              : access.connectorCounts());
    }
    return result;
  }

  private Map<String, Integer> connectorCounts(
      OverviewCaller caller, ServicesOverviewRequest r, String entityType) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    ListFilter filter = countFilter(caller, r, entityType);
    for (EntityDAO.ServiceTypeCount row :
        Entity.getEntityRepository(entityType).getDao().listCountByServiceType(filter)) {
      counts.merge(row.serviceType(), row.count(), Integer::sum);
    }
    return counts;
  }

  /**
   * Per-health-state counts, omitted entirely when the universe is too large to resolve. Omitting
   * is deliberate: an approximate tally is indistinguishable from an exact one to the caller, and
   * these numbers drive filter controls where a silently wrong count is worse than an absent one.
   */
  private Map<String, Map<String, Integer>> countsByHealth(
      Map<String, List<TypedKey>> universeKeys, Map<UUID, ServiceHealth> health) {
    Map<String, Map<String, Integer>> result = new LinkedHashMap<>();
    for (Map.Entry<String, List<TypedKey>> entry : universeKeys.entrySet()) {
      result.put(entry.getKey(), tallyHealth(entry.getValue(), health));
    }
    return result;
  }

  /**
   * Tallies health across a type's services.
   *
   * <p>The tally walks scanned keys, and that scan is bounded, whereas {@code counts} comes from an
   * uncapped {@code GROUP BY}. Rather than let the two disagree, {@link #countsByHealth} omits the
   * tally entirely when the universe is not resolvable — a service beyond the scan window has a
   * real health state, and reporting it as anything else (including "not run") would be a wrong
   * answer dressed up as a complete one.
   */
  private Map<String, Integer> tallyHealth(List<TypedKey> keys, Map<UUID, ServiceHealth> health) {
    Map<String, Integer> tally = new LinkedHashMap<>();
    for (TypedKey key : keys) {
      ServiceHealth state = health.getOrDefault(key.id(), ServiceHealth.NOT_RUN);
      tally.merge(state.value(), 1, Integer::sum);
    }
    return tally;
  }

  // ---------------------------------------------------------------- health

  /**
   * Whether health can be resolved for the whole counted universe.
   *
   * <p>Health is derived per service, so an aggregate over the universe costs one resolution per
   * service and is therefore bounded. A single *page* is not — see {@link #pageHealth}. Splitting
   * the two is what lets a large estate still get per-service health and a usable first page while
   * only the genuinely universe-wide answers step aside.
   */
  private boolean isUniverseResolvable(Map<String, Integer> counts, ServicesOverviewRequest r) {
    return isResolvable(counts, r.entityTypes());
  }

  /**
   * The health filter is gated on the listed types alone, not the universe. Gating it on the
   * universe would refuse a perfectly small list because some other service type is large, and the
   * only way out would be to shrink the universe too — which changes the very count maps the caller
   * drives their filter controls from.
   */
  private void assertHealthFilterIsSatisfiable(
      Map<String, Integer> counts, ServicesOverviewRequest r) {
    if (!nullOrEmpty(r.healths()) && !isResolvable(counts, r.listEntityTypes())) {
      throw new BadRequestException(
          String.format(
              "Cannot filter by health when a listed service type has more than %d services, "
                  + "because health must be resolved for every candidate before the list can be "
                  + "filtered. Narrow the request with q, listEntityType or domain.",
              ServicesOverviewRequest.MAX_WINDOW));
    }
  }

  private boolean isResolvable(Map<String, Integer> counts, Set<String> entityTypes) {
    return entityTypes.stream()
        .noneMatch(
            entityType -> counts.getOrDefault(entityType, 0) > ServicesOverviewRequest.MAX_WINDOW);
  }

  /** Health for every service in the universe — needed only by the tally and the health filter. */
  private Map<UUID, ServiceHealth> universeHealth(Map<String, List<TypedKey>> universeKeys) {
    Map<UUID, ServiceHealth> health = Map.of();
    if (!universeKeys.isEmpty()) {
      List<UUID> ids =
          universeKeys.values().stream().flatMap(List::stream).map(TypedKey::id).toList();
      health = healthProvider.healthByServiceId(ids);
    }
    return health;
  }

  /**
   * Health for the returned page. Costs the same three batched queries whatever the estate size,
   * because it resolves at most {@code limit} services — so {@code data[*].health} stays available
   * and exact even when the universe-wide tally cannot be computed.
   */
  private Map<UUID, ServiceHealth> pageHealth(
      ServicesOverviewRequest r, List<TypedKey> page, Map<UUID, ServiceHealth> universeHealth) {
    Map<UUID, ServiceHealth> health = universeHealth;
    if (r.includeHealth() && universeHealth.isEmpty() && !page.isEmpty()) {
      health = healthProvider.healthByServiceId(page.stream().map(TypedKey::id).toList());
    }
    return health;
  }

  /**
   * Keys for every service in the counted universe, i.e. ignoring the list-only selectors. Needed
   * whenever health is requested, because a health tally has to attribute every service in the
   * universe — including the ones with no pipelines, which no pipeline-side query can see.
   */
  private Map<String, List<TypedKey>> universeKeys(
      OverviewCaller caller, ServicesOverviewRequest r) {
    Map<String, List<TypedKey>> keys = new LinkedHashMap<>();
    for (String entityType : r.entityTypes()) {
      TypeAccess access = caller.of(entityType);
      keys.put(
          entityType,
          access.isDecidedInSql()
              ? scanKeys(
                  entityType,
                  countFilter(caller, r, entityType),
                  ServicesOverviewRequest.MAX_WINDOW,
                  true)
              : access.readableKeys());
    }
    return keys;
  }

  // ---------------------------------------------------------------- listing

  /**
   * Keys for the listed types, health-filtered where asked.
   *
   * <p>Health for the filter is resolved from the scanned keys themselves rather than from the
   * universe-wide map: the filter only ever narrows {@code data}, which is scoped to the listed
   * types, so it has no business depending on how large some unrelated service type happens to be.
   */
  private List<TypedKey> listKeys(OverviewCaller caller, ServicesOverviewRequest r) {
    List<List<TypedKey>> perType = new ArrayList<>();
    for (String entityType : r.listEntityTypes()) {
      perType.add(readableListKeys(caller, r, entityType));
    }
    Map<UUID, ServiceHealth> health = healthForFilter(r, perType);
    return merge(
        perType.stream().map(keys -> filterByHealth(keys, health, r)).toList(), r.ascending());
  }

  private Map<UUID, ServiceHealth> healthForFilter(
      ServicesOverviewRequest r, List<List<TypedKey>> perType) {
    Map<UUID, ServiceHealth> health = Map.of();
    if (!nullOrEmpty(r.healths())) {
      health =
          healthProvider.healthByServiceId(
              perType.stream().flatMap(List::stream).map(TypedKey::id).toList());
    }
    return health;
  }

  /** A type whose rows are checked one by one is listed from the rows already checked. */
  private List<TypedKey> readableListKeys(
      OverviewCaller caller, ServicesOverviewRequest r, String entityType) {
    TypeAccess access = caller.of(entityType);
    return access.isDecidedInSql()
        ? scanKeys(entityType, listFilter(caller, r, entityType), r.keyScanLimit(), r.ascending())
        : access.listedKeys(r.serviceTypes());
  }

  private List<TypedKey> scanKeys(
      String entityType, ListFilter filter, int limit, boolean ascending) {
    return Entity.getEntityRepository(entityType)
        .getDao()
        .listKeys(filter, limit, ascending)
        .stream()
        .map(row -> new TypedKey(entityType, row.name(), UUID.fromString(row.id())))
        .toList();
  }

  /**
   * Health cannot be pushed into SQL — it lives in the time-series table, not on the service row —
   * so it is applied after the scan. That is why {@link ServicesOverviewRequest#keyScanLimit()}
   * stops bounding the scan by {@code offset + limit} once a health filter is present.
   */
  private List<TypedKey> filterByHealth(
      List<TypedKey> keys, Map<UUID, ServiceHealth> health, ServicesOverviewRequest r) {
    List<TypedKey> result = keys;
    if (!nullOrEmpty(r.healths())) {
      result =
          keys.stream()
              .filter(
                  key -> r.healths().contains(health.getOrDefault(key.id(), ServiceHealth.NOT_RUN)))
              .toList();
    }
    return result;
  }

  /**
   * Merges the per-type lists into one globally ordered list.
   *
   * <p>A single sort rather than a k-way merge: with at most 13 already-ordered inputs the
   * asymptotic difference is a log factor on a list bounded by the pagination window, and the sort
   * is the version that stays obviously correct.
   *
   * <p>Ordering is decided here, in Java, so the result does not vary with the database's collation
   * (MySQL's default is case-insensitive, PostgreSQL's is not). The one place the database's own
   * order still matters is which rows a *truncated* per-type scan returns, so a type holding more
   * than {@code offset + limit} services can differ at the page boundary between engines. That only
   * bites at deep offsets on very large estates, which is the regime this endpoint already refuses
   * past {@link ServicesOverviewRequest#MAX_WINDOW}.
   */
  static List<TypedKey> merge(List<List<TypedKey>> perType, boolean ascending) {
    Comparator<TypedKey> byKey =
        Comparator.comparing(TypedKey::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(TypedKey::name)
            .thenComparing(key -> key.id().toString());
    Comparator<TypedKey> order = ascending ? byKey : byKey.reversed();
    return perType.stream().flatMap(List::stream).sorted(order).toList();
  }

  static List<TypedKey> slice(List<TypedKey> keys, int offset, int limit) {
    int from = Math.min(offset, keys.size());
    int to = Math.min(from + limit, keys.size());
    return keys.subList(from, to);
  }

  // ---------------------------------------------------------------- hydration

  private List<ServiceSummary> hydrate(
      List<TypedKey> page, Map<UUID, ServiceHealth> health, ServicesOverviewRequest r) {
    Map<UUID, ServiceSummary> byId = new HashMap<>();
    for (Map.Entry<String, List<UUID>> entry : groupByType(page).entrySet()) {
      hydrateType(entry.getKey(), entry.getValue(), r)
          .forEach(summary -> byId.put(summary.getId(), summary));
    }
    return page.stream()
        .map(key -> byId.get(key.id()))
        .filter(java.util.Objects::nonNull)
        .map(summary -> withHealth(summary, health, r))
        .toList();
  }

  private Map<String, List<UUID>> groupByType(List<TypedKey> page) {
    Map<String, List<UUID>> grouped = new LinkedHashMap<>();
    page.forEach(
        key -> grouped.computeIfAbsent(key.entityType(), type -> new ArrayList<>()).add(key.id()));
    return grouped;
  }

  @SuppressWarnings("unchecked")
  private List<ServiceSummary> hydrateType(
      String entityType, List<UUID> ids, ServicesOverviewRequest r) {
    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    List<EntityInterface<?>> entities =
        (List<EntityInterface<?>>) repository.getDao().findEntitiesByIds(ids, r.include());
    ((EntityRepository<EntityInterface<?>>) repository)
        .setFieldsInBulk(repository.getFields(SUMMARY_FIELDS), entities);
    return entities.stream().map(entity -> toSummary(entity, entityType)).toList();
  }

  private ServiceSummary withHealth(
      ServiceSummary summary, Map<UUID, ServiceHealth> health, ServicesOverviewRequest r) {
    return r.includeHealth()
        ? summary.withHealth(health.getOrDefault(summary.getId(), ServiceHealth.NOT_RUN))
        : summary;
  }

  private ServiceSummary toSummary(EntityInterface<?> entity, String entityType) {
    return new ServiceSummary()
        .withId(entity.getId())
        .withEntityType(entityType)
        .withName(entity.getName())
        .withDisplayName(entity.getDisplayName())
        .withFullyQualifiedName(entity.getFullyQualifiedName())
        .withDescription(entity.getDescription())
        .withServiceType(serviceTypeOf(entity))
        .withOwners(entity.getOwners())
        .withTags(entity.getTags())
        .withUpdatedAt(entity.getUpdatedAt())
        .withDeleted(Boolean.TRUE.equals(entity.getDeleted()));
  }

  /**
   * Every service entity declares a {@code serviceType} enum, but they are 13 unrelated generated
   * types with no shared interface, so the value is read reflectively rather than through a cast
   * ladder. The column is also generated from this same JSON field, so it always exists.
   */
  private String serviceTypeOf(EntityInterface<?> entity) {
    String serviceType = null;
    try {
      Object value = entity.getClass().getMethod("getServiceType").invoke(entity);
      serviceType = value == null ? null : String.valueOf(value);
    } catch (ReflectiveOperationException e) {
      LOG.warn("Service entity {} exposes no serviceType", entity.getClass().getSimpleName(), e);
    }
    return serviceType;
  }

  // ---------------------------------------------------------------- filters and totals

  /** Filters that scope the counted universe. Deliberately excludes the list-only selectors. */
  private ListFilter countFilter(
      OverviewCaller caller, ServicesOverviewRequest r, String entityType) {
    return scopedFilter(caller.securityContext(), r, entityType, caller.of(entityType).scope());
  }

  private ListFilter scopedFilter(
      SecurityContext securityContext,
      ServicesOverviewRequest r,
      String entityType,
      CallerScope scope) {
    ListFilter filter = new ListFilter(r.include()).withAccessScope(scope);
    if (r.excludeProvider() != null) {
      filter.addQueryParam("excludeProvider", r.excludeProvider().value());
    }
    if (!nullOrEmpty(r.q())) {
      filter.addQueryParam("nameFilter", r.q());
    }
    if (r.domainId() != null) {
      filter.addQueryParam("domainId", r.domainId().toString());
    }
    EntityUtil.addDomainQueryParam(securityContext, filter, entityType);
    return filter;
  }

  private ListFilter listFilter(
      OverviewCaller caller, ServicesOverviewRequest r, String entityType) {
    ListFilter filter = countFilter(caller, r, entityType);
    if (!nullOrEmpty(r.serviceTypes())) {
      filter.addQueryParam("connectorType", String.join(",", r.serviceTypes()));
    }
    return filter;
  }

  /**
   * Derived arithmetically from the count maps rather than queried. Buckets within one dimension are
   * disjoint — a service has exactly one connector type and exactly one health state — so summing
   * the selected buckets cannot double-count. Only when both selectors are active is there no single
   * map to sum, and then the already-materialized key list is the answer.
   */
  private int listTotal(
      Map<String, Integer> counts,
      Map<String, Map<String, Integer>> byConnector,
      List<TypedKey> keys,
      ServicesOverviewRequest r) {
    boolean hasConnector = !nullOrEmpty(r.serviceTypes());
    boolean hasHealth = !nullOrEmpty(r.healths());
    int total;
    if (hasHealth) {
      // A health filter forces the scan to cover the listed types in full, and those types are
      // asserted resolvable before we get here, so the filtered keys *are* the total. Deriving it
      // from healthCounts instead would report zero whenever that map is omitted for being
      // universe-unresolvable — a paging total of zero alongside a non-empty page.
      total = keys.size();
    } else if (hasConnector) {
      total = sumSelected(byConnector, r.listEntityTypes(), r.serviceTypes());
    } else {
      total = r.listEntityTypes().stream().mapToInt(type -> counts.getOrDefault(type, 0)).sum();
    }
    return total;
  }

  private int sumSelected(
      Map<String, Map<String, Integer>> nested, Set<String> entityTypes, Set<String> buckets) {
    int total = 0;
    for (String entityType : entityTypes) {
      Map<String, Integer> inner = nested.getOrDefault(entityType, Map.of());
      for (String bucket : buckets) {
        total += inner.getOrDefault(bucket, 0);
      }
    }
    return total;
  }

  private Map<String, Integer> sumInner(Map<String, Map<String, Integer>> nested) {
    Map<String, Integer> totals = new LinkedHashMap<>();
    nested.forEach(
        (entityType, inner) ->
            totals.put(entityType, inner.values().stream().mapToInt(Integer::intValue).sum()));
    return totals;
  }

  private int sum(Map<String, Integer> counts) {
    return counts.values().stream().mapToInt(Integer::intValue).sum();
  }

  private void logOverview(
      ServicesOverviewRequest r, Map<String, Integer> counts, int matchedKeys, int returned) {
    int total = sum(counts);
    LOG.debug(
        "services overview: universe={} listTypes={} total={} matchedKeys={} returned={} offset={} limit={}",
        r.entityTypes().size(),
        r.listEntityTypes().size(),
        total,
        matchedKeys,
        returned,
        r.offset(),
        r.limit());
    if (total > ServicesOverviewRequest.LARGE_ESTATE_WARN_THRESHOLD) {
      LOG.warn(
          "services overview: {} services exceeds {} — clients paginating this endpoint should expect server-side paging",
          total,
          ServicesOverviewRequest.LARGE_ESTATE_WARN_THRESHOLD);
    }
  }
}
