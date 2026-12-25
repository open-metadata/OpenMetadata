package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toMap;

import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.search.lineage.LineageDocuments;

/** Puts the matching assets in the order a query asks for. Equal ones follow by name. */
final class ImpactOrder {
  /** Counting what lies behind an asset walks the result once for each. */
  private static final int MAX_FOR_FURTHER_ASSETS = 5_000;

  private static final String TIER = "tier";
  private static final String USAGE = "usageSummary";
  private static final String NO_TIER = "~";

  private final LineageDocuments documents;

  ImpactOrder(final LineageDocuments documents) {
    this.documents = documents;
  }

  List<Integer> page(final Impact impact, final LineageQuery query) throws IOException {
    return query.getLimit() == 0
        ? List.of()
        : all(impact, query).stream().skip(query.getOffset()).limit(query.getLimit()).toList();
  }

  List<Integer> all(final Impact impact, final LineageQuery query) throws IOException {
    final Comparator<Integer> byName =
        Comparator.comparing(impact.nodes()::get, LineageNode.BY_NAME);
    return impact.reached().keySet().stream()
        .sorted(ranking(impact, query).thenComparing(byName))
        .toList();
  }

  private Comparator<Integer> ranking(final Impact impact, final LineageQuery query)
      throws IOException {
    final Comparator<Integer> byDepth =
        Comparator.comparingInt(node -> impact.reached().get(node).depth());
    return switch (query.getSort()) {
      case NAME -> (one, other) -> 0;
      case RESULT -> Comparator.comparing((Integer node) -> impact.reached().get(node).result())
          .thenComparing(byDepth);
      case TIER -> Comparator.comparing(tiers(impact)::get);
      case USAGE -> Comparator.comparing(usage(impact)::get, Comparator.reverseOrder());
      case FURTHER_ASSETS -> Comparator.comparing(
          furtherAssets(impact, query)::get, Comparator.reverseOrder());
      default -> byDepth;
    };
  }

  private Map<Integer, String> tiers(final Impact impact) throws IOException {
    return read(
        impact,
        TIER,
        document ->
            document.get(TIER) instanceof Map<?, ?> tier && tier.get("tagFQN") != null
                ? tier.get("tagFQN").toString()
                : NO_TIER);
  }

  private Map<Integer, Double> usage(final Impact impact) throws IOException {
    return read(
        impact,
        USAGE,
        document ->
            document.get(USAGE) instanceof Map<?, ?> usage
                    && usage.get("weeklyStats") instanceof Map<?, ?> weekly
                    && weekly.get("count") instanceof Number count
                ? count.doubleValue()
                : 0.0);
  }

  private <T> Map<Integer, T> read(
      final Impact impact, final String field, final Function<Map<String, Object>, T> value)
      throws IOException {
    final Map<UUID, Integer> byId = ImpactMatcher.byId(impact);
    final Map<UUID, Map<String, Object>> found =
        documents.documents(byId.keySet(), Set.of("id", field));
    final Map<Integer, T> values = new HashMap<>();
    byId.forEach((id, node) -> values.put(node, value.apply(found.getOrDefault(id, Map.of()))));
    return values;
  }

  static Map<Integer, Integer> furtherAssets(final Impact impact, final LineageQuery query) {
    final Collection<Integer> nodes = impact.reached().keySet();
    if (nodes.size() > MAX_FOR_FURTHER_ASSETS) {
      throw new BadRequestException(
          "Sorting by the assets behind each one works for up to %d assets, and this analysis has %d. Narrow it first."
              .formatted(MAX_FOR_FURTHER_ASSETS, nodes.size()));
    }
    final Reachability walked = new Reachability(impact.edges(), query.getDirection());
    return nodes.stream()
        .collect(
            toMap(
                node -> node,
                node -> {
                  final Set<Integer> behind = walked.from(Set.of(node), Set.of());
                  behind.remove(node);
                  return behind.size();
                }));
  }
}
