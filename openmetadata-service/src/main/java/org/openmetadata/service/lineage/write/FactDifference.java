package org.openmetadata.service.lineage.write;

import static java.util.stream.Collectors.toUnmodifiableSet;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.openmetadata.service.lineage.model.ColumnMapping;
import org.openmetadata.service.lineage.model.EdgeFact;
import org.openmetadata.service.lineage.model.LineageSource;
import org.openmetadata.service.lineage.model.StoredFact;

/**
 * What a write changes among the facts of one pair of assets. The rules are here and nowhere else;
 * nothing in this class reads or writes a database
 * (ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row).
 */
public record FactDifference(Set<Long> removed, List<Change> changed, Optional<EdgeFact> added) {

  /** A fact that stays, and what it says from now on. */
  public record Change(StoredFact stored, EdgeFact now) {
    // Being seen again is not a change: connectors send the same lineage every day.
    boolean isSeen() {
      final EdgeFact before = stored.fact();
      return !before.says(now) || before.times().createdAt() != now.times().createdAt();
    }
  }

  /**
   * A report replaces what the same source said before. A connector also replaces a fact that a bot
   * stored without naming its source: it is most likely the same connector's, from before it sent
   * one, and nothing else would ever remove it.
   */
  static FactDifference ofReport(final List<StoredFact> stored, final EdgeFact reported) {
    final LineageSource source = reported.key().source();
    return replacing(
        stored.stream()
            .filter(held -> held.fact().key().source() == source || isUnnamed(held, source))
            .toList(),
        reported,
        List.of());
  }

  /**
   * A report that is one of several in a batch replaces only the fact it names: the same source may
   * report the same pair through another pipeline in the next one. What the source no longer reports
   * is removed by the scope of the batch.
   */
  static FactDifference ofBatchedReport(final List<StoredFact> stored, final EdgeFact reported) {
    return replacing(
        stored.stream()
            .filter(
                held ->
                    held.fact().key().equals(reported.key())
                        || isUnnamed(held, reported.key().source()))
            .toList(),
        reported,
        List.of());
  }

  /** As {@link #ofBatchedReport}, but what the source said before about this edge stays. */
  static FactDifference ofBatchedAddition(final List<StoredFact> stored, final EdgeFact reported) {
    final EdgeFact joined =
        stored.stream()
            .map(StoredFact::fact)
            .filter(held -> held.key().equals(reported.key()))
            .findFirst()
            .map(held -> LineageAdditions.to(held, reported))
            .orElse(reported);
    return ofBatchedReport(stored, joined);
  }

  private static boolean isUnnamed(final StoredFact held, final LineageSource reporting) {
    return reporting.isConnector() && held.fact().key().source() == LineageSource.UNATTRIBUTED;
  }

  /**
   * An edit changes the fact the person was shown. A mapping they removed leaves every fact, or it
   * would come back from another source.
   */
  static FactDifference ofEdit(
      final List<StoredFact> stored, final Optional<EdgeFact> shown, final EdgeFact edited) {
    final Set<ColumnMapping> dropped =
        shown.map(EdgeFact::mappings).orElse(Set.of()).stream()
            .filter(mapping -> !edited.mappings().contains(mapping))
            .collect(toUnmodifiableSet());
    final List<StoredFact> held = shown.map(row -> standingFor(stored, row)).orElse(List.of());
    final List<StoredFact> replaced =
        stored.stream()
            .filter(fact -> held.contains(fact) || fact.fact().key().equals(edited.key()))
            .toList();
    final List<Change> others =
        stored.stream()
            .filter(fact -> !replaced.contains(fact))
            .map(fact -> new Change(fact, fact.fact().without(dropped)))
            .filter(change -> !change.stored().fact().equals(change.now()))
            .toList();
    return replacing(replaced, edited, others);
  }

  // A row does not say whether a bot or a person sent a Manual edge, so two facts can stand for it;
  // the one that also reads like it was the one shown.
  private static List<StoredFact> standingFor(final List<StoredFact> stored, final EdgeFact row) {
    final List<StoredFact> candidates =
        stored.stream().filter(held -> held.fact().mayBe(row)).toList();
    final List<StoredFact> alike =
        candidates.stream().filter(held -> held.fact().reads(row)).toList();
    return alike.isEmpty() ? candidates : alike;
  }

  private static FactDifference replacing(
      final List<StoredFact> replaced, final EdgeFact reported, final List<Change> others) {
    final Optional<StoredFact> same =
        replaced.stream().filter(held -> held.fact().key().equals(reported.key())).findFirst();
    final Set<Long> removed = new HashSet<>();
    replaced.stream()
        .filter(held -> same.filter(held::equals).isEmpty())
        .map(StoredFact::edgeKey)
        .forEach(removed::add);
    final List<Change> changed = new ArrayList<>(others);
    same.map(held -> new Change(held, reported.createdNoLaterThan(held.fact())))
        .filter(change -> !change.stored().fact().covers(change.now()))
        .ifPresent(changed::add);
    return new FactDifference(
        Set.copyOf(removed),
        List.copyOf(changed),
        same.isPresent() ? Optional.empty() : Optional.of(reported));
  }

  /** Whether readers would see a different edge, rather than the same one seen again later. */
  public boolean changesTheEdge() {
    return added.isPresent() || !removed.isEmpty() || changed.stream().anyMatch(Change::isSeen);
  }
}
