package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.openmetadata.mcp.tools.GetLineageTool.SlimEdge;
import org.openmetadata.mcp.tools.GetLineageTool.SlimLineage;
import org.openmetadata.mcp.util.McpParams;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Which lineage edges a caller wants, judged by the asset each edge leads to: the target of a
 * downstream edge, the source of an upstream one. "Tables only" is about what the lineage reaches,
 * not the assets it passes through, so excluding a hop never hides what lies past it.
 *
 * <p>It filters the slim graph, after the permission filter has run on the full one: filtering
 * first would let a non-admin lose everything past an excluded hop, since the permission filter
 * keeps only what stays connected to the root
 * (ADR:2026-12-16-mcp-lineage-filters-judge-edges-by-the-asset-they-lead-to).
 */
@Slf4j
record LineageEdgeFilter(
    Set<String> entityTypes,
    Set<String> excludedEntityTypes,
    Set<String> services,
    Set<String> owners) {

  record Result(SlimLineage lineage, int removedEdges) {}

  /** An FQN is unique only within its type: a Superset chart and dashboard can share one. */
  record Asset(String type, String fqn) {}

  private static final String PARAM_ENTITY_TYPES = "entityTypes";
  private static final String PARAM_EXCLUDE_ENTITY_TYPES = "excludeEntityTypes";
  private static final String PARAM_SERVICES = "services";
  private static final String PARAM_OWNERS = "owners";

  /**
   * Lower-cased: types are camelCase ids, names are typed by hand. Only the type lists are split on
   * commas, since a service or team name may contain one.
   */
  LineageEdgeFilter {
    entityTypes = normalized(splitOnCommas(entityTypes));
    excludedEntityTypes = normalized(splitOnCommas(excludedEntityTypes));
    services = normalized(services);
    owners = normalized(owners);
  }

  /**
   * @param knownTypes every entity type the server registers; a requested type outside it is an
   *     error, since it would otherwise filter nothing, or everything, without saying so
   */
  static LineageEdgeFilter fromParams(
      final Map<String, Object> params, final Set<String> knownTypes) {
    final LineageEdgeFilter filter =
        new LineageEdgeFilter(
            Set.copyOf(McpParams.getStringList(params, PARAM_ENTITY_TYPES)),
            Set.copyOf(McpParams.getStringList(params, PARAM_EXCLUDE_ENTITY_TYPES)),
            namesOf(params, PARAM_SERVICES),
            namesOf(params, PARAM_OWNERS));
    requireKnownTypes(filter.entityTypes(), knownTypes);
    requireKnownTypes(filter.excludedEntityTypes(), knownTypes);
    return filter;
  }

  private static void requireKnownTypes(final Set<String> types, final Set<String> knownTypes) {
    final Set<String> known = normalized(knownTypes);
    final List<String> unknown =
        types.stream().filter(type -> !known.contains(type)).sorted().toList();
    if (!unknown.isEmpty()) {
      throw new IllegalArgumentException(
          String.format(
              "Unknown entity type(s) %s in entityTypes or excludeEntityTypes; use types such as"
                  + " 'table', 'dashboard' or 'pipeline'",
              unknown));
    }
  }

  /** A name may contain a comma, so a lone string is one name, not a comma-separated list. */
  private static Set<String> namesOf(final Map<String, Object> params, final String key) {
    final Object value = params == null ? null : params.get(key);
    return value instanceof String name
        ? Set.of(name)
        : Set.copyOf(McpParams.getStringList(params, key));
  }

  boolean isActive() {
    return !entityTypes.isEmpty()
        || !excludedEntityTypes.isEmpty()
        || !services.isEmpty()
        || !owners.isEmpty();
  }

  /**
   * @param ownedAssets the graph's assets that {@link #owners} own, inherited owners
   *     included, as {@link LineageAssetOwners#ownedBy} reads them; ignored when no owner is asked
   *     for
   */
  Result apply(final SlimLineage slim, final Set<Asset> ownedAssets) {
    return isActive() ? filter(slim, ownedAssets) : new Result(slim, 0);
  }

  private Result filter(final SlimLineage slim, final Set<Asset> ownedAssets) {
    final List<SlimEdge> upstream =
        keep(
            slim.upstream(),
            edge -> leadsToWantedAsset(edge.fromType(), edge.fromFQN(), ownedAssets));
    final List<SlimEdge> downstream =
        keep(
            slim.downstream(),
            edge -> leadsToWantedAsset(edge.toType(), edge.toFQN(), ownedAssets));
    final int found = listOrEmpty(slim.upstream()).size() + listOrEmpty(slim.downstream()).size();
    return new Result(
        new SlimLineage(slim.root(), slim.rootId(), slim.rootType(), upstream, downstream),
        found - upstream.size() - downstream.size());
  }

  private static List<SlimEdge> keep(final List<SlimEdge> edges, final Predicate<SlimEdge> wanted) {
    return listOrEmpty(edges).stream().filter(wanted).toList();
  }

  /** The FQN is parsed only for a services filter, so a bad one cannot fail any other filter. */
  private boolean leadsToWantedAsset(
      final String type, final String fqn, final Set<Asset> ownedAssets) {
    return isWantedType(lowerCased(type))
        && (services.isEmpty() || isInWantedService(fqn))
        && (owners.isEmpty() || ownedAssets.contains(new Asset(type, fqn)));
  }

  private boolean isWantedType(final String type) {
    boolean included = entityTypes.isEmpty() || (type != null && entityTypes.contains(type));
    boolean excluded = type != null && excludedEntityTypes.contains(type);
    return included && !excluded;
  }

  private boolean isInWantedService(final String fqn) {
    final String service = serviceOf(fqn);
    return service != null && services.contains(service);
  }

  /**
   * An asset's FQN starts with its service, quoted when the name has dots. A one-segment FQN,
   * like a metric's, names no service, and neither does one that does not parse.
   */
  private static String serviceOf(final String fqn) {
    String service = null;
    try {
      final String root = fqn == null ? null : FullyQualifiedName.getRoot(fqn);
      service = root == null ? null : lowerCased(FullyQualifiedName.unquoteName(root));
    } catch (final IllegalArgumentException | ParseCancellationException e) {
      LOG.debug("Lineage asset FQN '{}' does not parse; it matches no service", fqn, e);
    }
    return service;
  }

  private static String lowerCased(final String value) {
    return value == null ? null : value.toLowerCase(Locale.ROOT);
  }

  private static Set<String> splitOnCommas(final Set<String> values) {
    return values == null
        ? Set.of()
        : values.stream()
            .flatMap(value -> Arrays.stream(value.split(",")))
            .collect(Collectors.toSet());
  }

  private static Set<String> normalized(final Set<String> values) {
    return values == null
        ? Set.of()
        : values.stream()
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .map(LineageEdgeFilter::lowerCased)
            .collect(Collectors.toUnmodifiableSet());
  }
}
