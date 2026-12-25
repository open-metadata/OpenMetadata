package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toSet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.ImpactDepthCount;
import org.openmetadata.schema.api.lineage.ImpactGroup;
import org.openmetadata.schema.api.lineage.ImpactGroupCount;
import org.openmetadata.schema.api.lineage.ImpactGroupCounts;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.ImpactedAsset;
import org.openmetadata.schema.api.lineage.ImpactedColumn;
import org.openmetadata.schema.api.lineage.LineageAnswer;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageColumn;
import org.openmetadata.service.lineage.model.LineageEdge;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.SqlColumnStore;
import org.openmetadata.service.search.lineage.LineageDocuments;
import org.openmetadata.service.search.lineage.LineageDocuments.ValueCounts;

/** Turns what a change gets to into counts, groups and one page of rows. */
final class AnswerWriter {
  /** What a row of the analysis shows of an asset. */
  static final Set<String> ROW_FIELDS =
      Set.of(
          "id",
          "name",
          "displayName",
          "fullyQualifiedName",
          Entity.FIELD_ENTITY_TYPE,
          "deleted",
          "owners",
          "domains",
          "dataProducts",
          "tier",
          "tags",
          "certification",
          "service",
          "serviceType",
          "database",
          "databaseSchema",
          "usageSummary");

  private static final int MAX_VALUES_IN_A_GROUP = 200;

  private final SqlColumnStore columns;
  private final LineageDocuments documents;

  AnswerWriter(final SqlColumnStore columns, final LineageDocuments documents) {
    this.columns = columns;
    this.documents = documents;
  }

  static LineageAnswer counts(final Impact impact) {
    final Map<String, Integer> results = new HashMap<>();
    impact
        .reached()
        .values()
        .forEach(asset -> results.merge(asset.result().value(), 1, Integer::sum));
    return new LineageAnswer()
        .withTotal(impact.reached().size())
        .withResults(results)
        .withTotalColumns(
            impact.reached().values().stream().mapToInt(asset -> asset.columns().size()).sum())
        .withDepths(depths(impact))
        .withHiddenAssets(impact.hidden())
        .withTruncatedBy(impact.truncation().orElse(null));
  }

  private static List<ImpactDepthCount> depths(final Impact impact) {
    final Map<Integer, Map<String, Integer>> byDepth = new TreeMap<>();
    impact
        .reached()
        .forEach(
            (node, asset) ->
                byDepth
                    .computeIfAbsent(asset.depth(), key -> new TreeMap<>())
                    .merge(impact.nodes().get(node).entityType(), 1, Integer::sum));
    return byDepth.entrySet().stream()
        .map(
            depth ->
                new ImpactDepthCount()
                    .withDepth(depth.getKey())
                    .withAssets(depth.getValue().values().stream().mapToInt(count -> count).sum())
                    .withByType(depth.getValue()))
        .toList();
  }

  List<ImpactGroupCounts> groups(final Impact impact, final Collection<ImpactGroup> wanted)
      throws IOException {
    final List<ImpactGroupCounts> groups = new ArrayList<>();
    for (final ImpactGroup group : wanted) {
      final Optional<String> field = GroupField.of(group);
      groups.add(
          field.isPresent()
              ? inSearch(impact, group, field.get())
              : counted(impact, group).withBy(group));
    }
    return groups;
  }

  private ImpactGroupCounts inSearch(
      final Impact impact, final ImpactGroup group, final String field) throws IOException {
    final ValueCounts counts =
        impact.reached().isEmpty()
            ? new ValueCounts(Map.of(), Map.of(), 0)
            : documents.countValues(
                ImpactMatcher.byId(impact).keySet(), field, MAX_VALUES_IN_A_GROUP);
    return new ImpactGroupCounts()
        .withBy(group)
        .withField(field)
        .withValues(largestFirst(counts.byValue(), counts.spelled()))
        .withWithout(counts.without());
  }

  private static ImpactGroupCounts counted(final Impact impact, final ImpactGroup group) {
    final Map<String, Integer> counts = new HashMap<>();
    impact
        .reached()
        .values()
        .forEach(
            asset ->
                counts.merge(
                    group == ImpactGroup.DEPTH
                        ? String.valueOf(asset.depth())
                        : asset.result().value(),
                    1,
                    Integer::sum));
    return new ImpactGroupCounts().withValues(largestFirst(counts, Map.of())).withWithout(0);
  }

  private static List<ImpactGroupCount> largestFirst(
      final Map<String, Integer> counts, final Map<String, String> labels) {
    return counts.entrySet().stream()
        .sorted(
            Map.Entry.<String, Integer>comparingByValue()
                .reversed()
                .thenComparing(Map.Entry.comparingByKey()))
        .map(
            value ->
                new ImpactGroupCount()
                    .withValue(value.getKey())
                    .withLabel(labels.getOrDefault(value.getKey(), value.getKey()))
                    .withAssets(value.getValue()))
        .toList();
  }

  /** The rows of these assets, in this order. */
  List<ImpactedAsset> rows(
      final List<Integer> page,
      final Impact impact,
      final LineageQuery query,
      final Set<Integer> endpoints)
      throws IOException {
    final Map<UUID, Map<String, Object>> read =
        documents.documents(
            page.stream().map(node -> impact.nodes().get(node).entityId()).toList(), ROW_FIELDS);
    final Map<Integer, List<ImpactedColumn>> reachedColumns =
        columns(page, impact, query.getDirection());
    final ChangeType change = ChangeType.of(query.getChange());
    return page.stream()
        .map(
            node -> {
              final LineageNode asset = impact.nodes().get(node);
              final ReachedAsset reached = impact.reached().get(node);
              return new ImpactedAsset()
                  .withAsset(read.getOrDefault(asset.entityId(), described(asset)))
                  .withDepth(reached.depth())
                  .withResult(reached.result())
                  .withConsequence(
                      reached.result() == ImpactResult.AFFECTED ? change.at(reached.depth()) : null)
                  .withEndpoint(endpoints.contains(node))
                  .withColumns(reachedColumns.getOrDefault(node, List.of()));
            })
        .toList();
  }

  /** What can be said of an asset that search does not have yet. */
  private static Map<String, Object> described(final LineageNode asset) {
    return Map.of(
        "id",
        asset.entityId().toString(),
        "name",
        asset.name(),
        "fullyQualifiedName",
        asset.fqn(),
        Entity.FIELD_ENTITY_TYPE,
        asset.entityType());
  }

  private Map<Integer, List<ImpactedColumn>> columns(
      final List<Integer> page, final Impact impact, final LineageDirection direction) {
    final Map<Integer, Integer> depths = new HashMap<>();
    page.forEach(node -> depths.putAll(impact.reached().get(node).columns()));
    final Map<Integer, List<LineageEdge>> leading =
        impact.columnEdges().stream()
            .filter(edge -> depths.containsKey(edge.far(direction)))
            .collect(groupingBy(edge -> edge.far(direction)));
    final Set<Integer> named = new HashSet<>(depths.keySet());
    leading.values().forEach(edges -> edges.forEach(edge -> named.add(edge.near(direction))));
    final Map<Integer, LineageColumn> read = columns.read(named);
    final Map<Integer, String> functions = functions(leading, depths.keySet(), direction);
    return depths.entrySet().stream()
        .map(
            column ->
                Map.entry(
                    read.get(column.getKey()).nodeKey(),
                    new ImpactedColumn()
                        .withName(fqn(read.get(column.getKey()), impact))
                        .withDepth(column.getValue())
                        .withFunction(functions.get(column.getKey()))
                        .withFrom(
                            leading.getOrDefault(column.getKey(), List.of()).stream()
                                .map(edge -> fqn(read.get(edge.near(direction)), impact))
                                .distinct()
                                .sorted()
                                .toList())))
        .sorted(Comparator.comparing(column -> column.getValue().getName()))
        .collect(groupingBy(Map.Entry::getKey, mapping(Map.Entry::getValue, toList())));
  }

  private static String fqn(final LineageColumn column, final Impact impact) {
    final LineageNode asset = impact.nodes().get(column.nodeKey());
    return column.fqn(asset.fqn());
  }

  // Downstream the reached column is the one that is made; upstream it is what others are made of.
  private Map<Integer, String> functions(
      final Map<Integer, List<LineageEdge>> leading,
      final Set<Integer> reached,
      final LineageDirection direction) {
    return direction == LineageDirection.DOWNSTREAM
        ? columns.functions(
            leading.values().stream()
                .flatMap(List::stream)
                .map(LineageEdge::edgeKey)
                .collect(toSet()),
            reached)
        : Map.of();
  }
}
