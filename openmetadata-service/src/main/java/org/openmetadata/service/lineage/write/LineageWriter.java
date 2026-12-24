package org.openmetadata.service.lineage.write;

import static java.util.stream.Collectors.toUnmodifiableSet;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.lineage.metrics.LineageMetrics;
import org.openmetadata.service.lineage.model.ColumnMapping;
import org.openmetadata.service.lineage.model.ColumnName;
import org.openmetadata.service.lineage.model.EdgeEnds;
import org.openmetadata.service.lineage.model.EdgeFact;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.model.StoredFact;
import org.openmetadata.service.lineage.sql.LineageFactRepository;
import org.openmetadata.service.lineage.sql.LineageFactRepository.Pair;
import org.openmetadata.service.lineage.sql.LineageRemovals;
import org.openmetadata.service.lineage.sync.LineageChangeLog;

/**
 * Keeps the lineage tables in step with the relationship rows. Everything that writes or removes a
 * lineage row says so here, in the same transaction, so the two commit or roll back together
 * (ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row).
 */
public final class LineageWriter {
  private final LineageFactRepository facts;
  private final LineageRemovals removals;
  private final LineageChangeLog changeLog;
  private final Predicate<String> isBot;
  private final LongSupplier clock;

  public LineageWriter(
      final LineageFactRepository facts,
      final LineageChangeLog changeLog,
      final Predicate<String> isBot,
      final LongSupplier clock) {
    this.facts = facts;
    this.removals = new LineageRemovals(facts);
    this.changeLog = changeLog;
    this.isBot = isBot;
    this.clock = clock;
  }

  /**
   * {@code author}, the authenticated caller, reported this edge. {@code details} is null when all
   * that is known is that the edge exists.
   */
  public void report(final EdgeEnds ends, final LineageDetails details, final String author) {
    if (!isRollup(details)) {
      final EdgeFact said = fact(ends, details, author);
      change(ends, stored -> FactDifference.ofReport(stored, said), details);
    }
  }

  /**
   * {@code author} sent the whole edge, which read {@code before} until now, or null when it is new.
   * A person who sends back an edge with the source it was shown with has edited it: that is how the
   * UI saves an edit.
   */
  public void put(
      final EdgeEnds ends,
      final LineageDetails before,
      final LineageDetails after,
      final String author) {
    final boolean edited =
        before != null && before.getSource() == after.getSource() && !isBot.test(author);
    if (edited) {
      edit(ends, before, after, author);
    } else {
      report(ends, after, author);
    }
  }

  /** As {@link #report}, for one of several edges reported together. */
  public void reportInBatch(
      final EdgeEnds ends, final LineageDetails details, final String author) {
    if (!isRollup(details)) {
      final EdgeFact said = fact(ends, details, author);
      change(ends, stored -> FactDifference.ofBatchedReport(stored, said), details);
    }
  }

  /** As {@link #reportInBatch}, from a source that sees only some of the edge at a time. */
  public void addInBatch(final EdgeEnds ends, final LineageDetails details, final String author) {
    if (!isRollup(details)) {
      final EdgeFact said = fact(ends, details, author);
      change(ends, stored -> FactDifference.ofBatchedAddition(stored, said), details);
    }
  }

  /** {@code author} changed the edge they were shown from {@code before} to {@code after}. */
  public void edit(
      final EdgeEnds ends,
      final LineageDetails before,
      final LineageDetails after,
      final String author) {
    if (!isRollup(after)) {
      final Optional<EdgeFact> shown =
          isRollup(before)
              ? Optional.empty()
              : Optional.of(fact(ends, before, before.getUpdatedBy()));
      final EdgeFact edited = fact(ends, after, author);
      change(ends, stored -> FactDifference.ofEdit(stored, shown, edited), after);
    }
  }

  /** The edge is gone, whoever reported it. */
  public void remove(final UUID fromId, final UUID toId) {
    facts
        .storedPair(fromId, toId)
        .ifPresent(
            pair -> {
              final Set<Long> edges =
                  facts.lock(pair).stream().map(StoredFact::edgeKey).collect(toUnmodifiableSet());
              facts.delete(edges);
              changeLog.record(edges.isEmpty() ? List.of() : pair.nodes());
            });
  }

  /** The edges these rows stated are gone, whoever reported them. */
  public void removeRows(final List<EntityRelationshipObject> rows) {
    rows.forEach(row -> remove(UUID.fromString(row.getFromId()), UUID.fromString(row.getToId())));
  }

  /**
   * What {@code source} said about the edges into this asset, or run by it, is withdrawn, except
   * what is in {@code batch}.
   */
  public void removeReported(final UUID assetId, final String source, final ReportedBatch batch) {
    Arrays.stream(LineageDetails.Source.values())
        .filter(known -> known.value().equals(source))
        .filter(known -> known != LineageDetails.Source.CHILD_ASSETS)
        .flatMap(known -> Stream.of(LineageSource.of(known, true), LineageSource.of(known, false)))
        .distinct()
        .forEach(
            stored ->
                facts
                    .nodesOf(List.of(assetId))
                    .forEach(
                        node -> changeLog.record(removals.removeReported(node, stored, batch))));
  }

  /** The assets are deleted for good, with their columns and every edge that ends at one of them. */
  public void removeAssets(final String type, final Collection<UUID> ids) {
    final List<Integer> nodes = facts.nodesOf(List.copyOf(ids));
    if (!nodes.isEmpty()) {
      final Set<Integer> changed = new HashSet<>();
      reportedBy(type)
          .ifPresent(
              source -> nodes.forEach(node -> changed.addAll(removals.removeRunBy(node, source))));
      changed.addAll(removals.removeAssets(nodes));
      changeLog.record(changed);
    }
  }

  /** These assets got a new name, or were deleted or restored without being removed. */
  public void renameAssets(final Collection<EntityReference> assets) {
    changeLog.record(facts.rename(assets));
  }

  /** An asset got a new name, and with it the assets of these types that are inside it. */
  public void renameInside(final String oldFqn, final String newFqn, final List<String> types) {
    changeLog.record(facts.renameInside(oldFqn, newFqn, types));
  }

  /** Columns of an asset changed name, or are gone. Both are given as the whole column name. */
  public void renameColumns(
      final EntityReference asset, final Map<String, String> renamed, final List<String> removed) {
    final String fqn = asset.getFullyQualifiedName();
    final Map<ColumnName, ColumnName> names = new HashMap<>();
    renamed.forEach((from, to) -> names.put(ColumnName.of(from, fqn), ColumnName.of(to, fqn)));
    final Set<ColumnName> gone =
        removed.stream()
            .map(column -> ColumnName.of(column, fqn))
            .filter(column -> !names.containsKey(column))
            .collect(toUnmodifiableSet());
    facts
        .nodesOf(List.of(asset.getId()))
        .forEach(node -> changeLog.record(removals.renameColumns(node, names, gone)));
  }

  private void change(
      final EdgeEnds ends,
      final Function<List<StoredFact>, FactDifference> compare,
      final LineageDetails details) {
    final Pair pair = LineageMetrics.timeWriteStep("resolve", () -> facts.pair(ends));
    final List<StoredFact> stored = LineageMetrics.timeWriteStep("lock", () -> facts.lock(pair));
    LineageMetrics.timeWriteStep("store", () -> store(pair, compare.apply(stored), details));
  }

  private boolean store(
      final Pair pair, final FactDifference difference, final LineageDetails details) {
    facts.apply(pair, difference, details == null ? null : details.getPipeline());
    final boolean changed = difference.changesTheEdge();
    if (changed) {
      changeLog.record(pair.nodes());
    }
    return changed;
  }

  private EdgeFact fact(final EdgeEnds ends, final LineageDetails given, final String author) {
    final LineageDetails details = given == null ? new LineageDetails() : given;
    final long now = clock.getAsLong();
    final EntityReference pipeline = details.getPipeline();
    return new EdgeFact(
        new EdgeFact.Key(pipeline == null ? null : pipeline.getId(), source(given, author)),
        new EdgeFact.Times(
            Optional.ofNullable(details.getCreatedAt()).orElse(now),
            Optional.ofNullable(details.getUpdatedAt()).orElse(now)),
        payload(details),
        mappings(ends, details));
  }

  // Only a Manual edge, or one with no source, can be a person's; the others need no look at who.
  private LineageSource source(final LineageDetails details, final String author) {
    final LineageDetails.Source given = details == null ? null : details.getSource();
    final boolean named = given != null && given != LineageDetails.Source.MANUAL;
    return LineageSource.of(given, details != null && !named && !isBot.test(author));
  }

  private static EdgeFact.Payload payload(final LineageDetails details) {
    final boolean hasHops = !nullOrEmpty(details.getTempLineageTables());
    return new EdgeFact.Payload(
        textOrNull(details.getSqlQuery()),
        textOrNull(details.getDescription()),
        hasHops ? JsonUtils.pojoToJson(details.getTempLineageTables()) : null,
        details.getCreatedBy(),
        details.getUpdatedBy());
  }

  private static Set<ColumnMapping> mappings(final EdgeEnds ends, final LineageDetails details) {
    return listOrEmpty(details.getColumnsLineage()).stream()
        .filter(mapping -> mapping.getToColumn() != null)
        .filter(mapping -> !nullOrEmpty(mapping.getFromColumns()))
        .map(mapping -> mapping(ends, mapping))
        .collect(toUnmodifiableSet());
  }

  private static ColumnMapping mapping(final EdgeEnds ends, final ColumnLineage mapping) {
    return new ColumnMapping(
        ColumnName.of(mapping.getToColumn(), ends.to().getFullyQualifiedName()),
        textOrNull(mapping.getFunction()),
        mapping.getFromColumns().stream()
            .map(column -> ColumnName.of(column, ends.from().getFullyQualifiedName()))
            .collect(toUnmodifiableSet()));
  }

  private static String textOrNull(final String text) {
    return nullOrEmpty(text) ? null : text;
  }

  private static boolean isRollup(final LineageDetails details) {
    return details != null && details.getSource() == LineageDetails.Source.CHILD_ASSETS;
  }

  /** What an asset that can run an edge reports it as. */
  private static Optional<LineageSource> reportedBy(final String entityType) {
    return switch (entityType) {
      case Entity.PIPELINE -> Optional.of(LineageSource.PIPELINE);
      case Entity.STORED_PROCEDURE -> Optional.of(LineageSource.QUERY);
      default -> Optional.empty();
    };
  }
}
