package org.openmetadata.service.lineage.sql;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static java.util.stream.Collectors.toUnmodifiableSet;
import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.ColumnMapping;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.EdgeEnds;
import org.openmetadata.service.lineage.model.EdgeFact;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.model.StoredFact;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.DetailRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.EdgeRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.KeyRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.MappingRow;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewEdge;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewMapping;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NewNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.NodeDAO;
import org.openmetadata.service.lineage.sql.SharedRows.AssetColumn;
import org.openmetadata.service.lineage.write.FactDifference;
import org.openmetadata.service.util.FullyQualifiedName;

/** Reads and stores the facts of one pair of assets, inside the caller's transaction. */
public final class LineageFactRepository {
  private static final int NO_PIPELINE = 0;

  /** The keys of the assets a pair joins. */
  public record Pair(int fromKey, int toKey) {
    public List<Integer> nodes() {
      return List.of(fromKey, toKey);
    }
  }

  private final EdgeHistory history;

  public LineageFactRepository(final EdgeHistory history) {
    this.history = history;
  }

  private record Mapping(int mappingNo, ColumnName to, String function) {}

  /** The pair's keys, giving each asset one if it has no lineage yet. */
  public Pair pair(final EdgeEnds ends) {
    final Map<String, Integer> keys = shared().nodeKeys(List.of(ends.from(), ends.to()));
    return new Pair(keys.get(ends.fromId().toString()), keys.get(ends.toId().toString()));
  }

  /** The pair's keys if both assets have lineage, without giving them any. */
  public Optional<Pair> storedPair(final UUID fromId, final UUID toId) {
    final Map<String, Integer> keys =
        nodes().find(List.of(fromId.toString(), toId.toString())).stream()
            .collect(toMap(KeyRow::naturalKey, KeyRow::rowKey));
    final Integer from = keys.get(fromId.toString());
    final Integer to = keys.get(toId.toString());
    return from == null || to == null ? Optional.empty() : Optional.of(new Pair(from, to));
  }

  public List<StoredFact> lock(final Pair pair) {
    return edges().lockBetween(pair.fromKey(), pair.toKey()).stream()
        .map(row -> new StoredFact(row.edgeKey(), fact(row)))
        .toList();
  }

  public void apply(
      final Pair pair, final FactDifference difference, final EntityReference pipeline) {
    delete(difference.removed());
    difference.changed().forEach(change -> store(pair, change.stored(), change.now()));
    difference.added().ifPresent(fact -> add(pair, fact, pipeline));
  }

  public void delete(final Set<Long> edgeKeys) {
    for (final List<Long> chunk : chunks(edgeKeys)) {
      edges().lockAll(chunk);
      history.gone(chunk, System.currentTimeMillis());
      edges().deleteMappings(chunk);
      edges().deleteDetails(chunk);
      edges().delete(chunk);
    }
  }

  /** The keys of those of these assets that have lineage. */
  public List<Integer> nodesOf(final List<UUID> assetIds) {
    return chunks(assetIds.stream().map(UUID::toString).toList()).stream()
        .flatMap(chunk -> nodes().find(chunk).stream())
        .map(KeyRow::rowKey)
        .toList();
  }

  /**
   * Stores what these assets are called now and whether they are deleted. Returns the keys of those
   * that have lineage and changed.
   */
  public List<Integer> rename(final Collection<EntityReference> assets) {
    final List<String> renamed =
        assets.stream()
            .map(NewNode::of)
            .filter(asset -> nodes().rename(asset) > 0)
            .map(NewNode::entityId)
            .toList();
    return chunks(renamed).stream()
        .flatMap(chunk -> nodes().find(chunk).stream())
        .map(KeyRow::rowKey)
        .toList();
  }

  /** As {@link #rename}, for the assets of these types inside one that got a new name. */
  public List<Integer> renameInside(
      final String oldFqn, final String newFqn, final List<String> types) {
    final String newHash = FullyQualifiedName.buildHash(newFqn);
    nodes().renameInside(oldFqn, newFqn, FullyQualifiedName.buildHash(oldFqn), newHash, types);
    return nodes().inside(newHash, Integer.MAX_VALUE);
  }

  private void add(final Pair pair, final EdgeFact fact, final EntityReference pipeline) {
    final int viaKey =
        fact.key().pipelineId() == null
            ? NO_PIPELINE
            : shared().nodeKeys(List.of(pipeline)).get(pipeline.getId().toString());
    final NewEdge edge =
        new NewEdge(
            pair.fromKey(),
            pair.toKey(),
            viaKey,
            fact.key().source().code(),
            fact.times().createdAt(),
            fact.times().lastSeenAt());
    edges().add(edge);
    history.appeared(edge, System.currentTimeMillis());
    final long edgeKey = edges().lock(edge);
    storeDetail(edgeKey, fact.payload());
    storeMappings(pair, edgeKey, fact.mappings());
  }

  private void store(final Pair pair, final StoredFact stored, final EdgeFact now) {
    final long edgeKey = stored.edgeKey();
    edges().see(edgeKey, now.times().createdAt(), now.times().lastSeenAt());
    if (!stored.fact().payload().equals(now.payload())) {
      storeDetail(edgeKey, now.payload());
    }
    if (!stored.fact().mappings().equals(now.mappings())) {
      storeMappings(pair, edgeKey, now.mappings());
    }
  }

  private void storeDetail(final long edgeKey, final EdgeFact.Payload payload) {
    final List<String> texts =
        Stream.of(payload.sql(), payload.description()).filter(Objects::nonNull).toList();
    final Map<String, Integer> textKeys = shared().textKeys(texts);
    edges().deleteDetails(List.of(edgeKey));
    edges()
        .addDetail(
            new DetailRow(
                edgeKey,
                textKeys.get(payload.sql()),
                textKeys.get(payload.description()),
                payload.tempTables(),
                payload.createdBy(),
                payload.updatedBy()));
  }

  private void storeMappings(
      final Pair pair, final long edgeKey, final Set<ColumnMapping> mappings) {
    edges().deleteMappings(List.of(edgeKey));
    final Map<String, Integer> functions =
        shared().textKeys(mappings.stream().map(ColumnMapping::function).toList());
    final Map<AssetColumn, Integer> columns =
        shared()
            .columnKeys(mappings.stream().flatMap(mapping -> columnsOf(pair, mapping)).toList());
    final List<NewMapping> rows = new ArrayList<>();
    final Map<ColumnName, Integer> numbers = new HashMap<>();
    for (final ColumnMapping mapping : mappings) {
      final int number = numbers.merge(mapping.to(), 0, (last, first) -> last + 1);
      final int toColumn = columns.get(new AssetColumn(pair.toKey(), mapping.to()));
      mapping
          .from()
          .forEach(
              source ->
                  rows.add(
                      new NewMapping(
                          edgeKey,
                          toColumn,
                          number,
                          columns.get(new AssetColumn(pair.fromKey(), source)),
                          functions.get(mapping.function()))));
    }
    chunks(rows).forEach(edges()::addMappings);
  }

  private static Stream<AssetColumn> columnsOf(final Pair pair, final ColumnMapping mapping) {
    return Stream.concat(
        Stream.of(new AssetColumn(pair.toKey(), mapping.to())),
        mapping.from().stream().map(source -> new AssetColumn(pair.fromKey(), source)));
  }

  private EdgeFact fact(final EdgeRow row) {
    return new EdgeFact(
        new EdgeFact.Key(
            row.pipelineId() == null ? null : UUID.fromString(row.pipelineId()),
            LineageSource.ofCode(row.source())),
        new EdgeFact.Times(row.createdAt(), row.lastSeenAt()),
        new EdgeFact.Payload(
            row.sqlText(), row.description(), row.tempTables(), row.createdBy(), row.updatedBy()),
        mappings(row.edgeKey()));
  }

  private Set<ColumnMapping> mappings(final long edgeKey) {
    final Map<Mapping, Set<ColumnName>> sources =
        edges().mappings(edgeKey).stream()
            .collect(groupingBy(LineageFactRepository::group, mapping(this::source, toSet())));
    return sources.entrySet().stream()
        .map(
            entry ->
                new ColumnMapping(
                    entry.getKey().to(), entry.getKey().function(), Set.copyOf(entry.getValue())))
        .collect(toUnmodifiableSet());
  }

  private static Mapping group(final MappingRow row) {
    return new Mapping(
        row.mappingNo(), new ColumnName(row.toName(), row.toWhole()), row.functionText());
  }

  private ColumnName source(final MappingRow row) {
    return new ColumnName(row.fromName(), row.fromWhole());
  }

  private static SharedRows shared() {
    return new SharedRows(Entity.getCollectionDAO());
  }

  private static NodeDAO nodes() {
    return Entity.getCollectionDAO().lineageNodeDAO();
  }

  private static EdgeDAO edges() {
    return Entity.getCollectionDAO().lineageEdgeDAO();
  }
}
