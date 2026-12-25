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

package org.openmetadata.service.migration.utils.v220.lineage;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toSet;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.lineage.AssetNames.StoredAsset;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.Pair;
import org.openmetadata.service.migration.utils.v220.lineage.LineageAssets.Asset;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRows.Row;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRows.Stated;
import org.openmetadata.service.migration.utils.v220.lineage.StoredFacts.StoredFact;
import org.openmetadata.service.migration.utils.v220.lineage.StoredFacts.StoredPair;

/**
 * Makes the lineage tables hold what {@code entity_relationship} holds. The first run copies every
 * edge. A later run repairs what differs and leaves the rest alone, so a run that was interrupted is
 * finished by running it again, and a run that changes nothing shows the two agree.
 *
 * <p>Each page of rows is one transaction: it writes what differs, reads it back and compares it
 * again, and fails if the tables still disagree with the rows it read
 * (ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row).
 */
@Slf4j
public final class LineageRowCopier {
  public static final String STEP_NAME = "copyLineageToEdgeFacts";

  private static final int PAIRS_PER_PAGE = 500;
  private static final int LOG_EVERY_PAGES = 100;

  /**
   * PostgreSQL gathers statistics on a new table only after a minute or so. Until then it scans the
   * tables for each page, slower with every page, so they are gathered here as the tables grow.
   */
  private static final Set<Integer> STATISTICS_AFTER_PAGES = Set.of(5, 50, 500);

  private static final String GATHER_STATISTICS =
      "ANALYZE lineage_node, lineage_edge, lineage_edge_detail, lineage_column,"
          + " lineage_column_edge, lineage_text";

  /**
   * Edges the rows state; edges and asset names that differed and were written; and edges no row has
   * any more.
   */
  public record Result(long edges, long differed, long removed) {
    public boolean agreed() {
      return differed == 0 && removed == 0;
    }

    private Result plus(final Result other) {
      return new Result(edges + other.edges, differed + other.differed, removed + other.removed);
    }
  }

  /** What a run does with an edge that differs. */
  public enum Mode {
    REPAIR,
    REPORT
  }

  private static final Result NOTHING = new Result(0, 0, 0);

  private final Handle handle;
  private final ConnectionType dialect;
  private final Mode mode;
  private final LineageRows rows;
  private final StoredFacts stored;
  private final FactInserts inserts;
  private final AssetNames names;

  private LineageRowCopier(final Handle handle, final ConnectionType dialect, final Mode mode) {
    this.handle = handle;
    this.dialect = dialect;
    this.mode = mode;
    this.rows = new LineageRows(handle, dialect);
    this.stored = new StoredFacts(handle);
    this.inserts = new FactInserts(handle);
    this.names = new AssetNames(handle, dialect);
  }

  public static Result run(final Handle handle, final ConnectionType dialect, final Mode mode) {
    final LineageRowCopier copier = new LineageRowCopier(handle, dialect, mode);
    final Result result =
        copier.compareRows().plus(copier.compareFacts()).plus(copier.compareNames());
    LOG.info(
        "Lineage tables: {} edges, {} differed from their row, {} had no row ({})",
        result.edges(),
        result.differed(),
        result.removed(),
        mode);
    return result;
  }

  private Result compareRows() {
    Result total = NOTHING;
    int pages = 0;
    Row last = Row.START;
    List<Integer> lengths = rows.pageLengthsAfter(last);
    while (!lengths.isEmpty()) {
      for (final int length : lengths) {
        final List<Row> page = rows.pageAfter(last, length);
        total = total.plus(handle.inTransaction(transaction -> comparePage(page)));
        last = page.isEmpty() ? last : page.getLast();
        pages++;
        afterPage(pages, total);
      }
      lengths = rows.pageLengthsAfter(last);
    }
    return total;
  }

  private void afterPage(final int pages, final Result total) {
    if (dialect == ConnectionType.POSTGRES && STATISTICS_AFTER_PAGES.contains(pages)) {
      handle.execute(GATHER_STATISTICS);
    }
    if (pages % LOG_EVERY_PAGES == 0) {
      LOG.info("Lineage tables: {} edges compared so far", total.edges());
    }
  }

  private Result comparePage(final List<Row> page) {
    final Stated stated = rows.stated(page);
    final List<CopiedFact> different = different(stated.facts());
    if (mode == Mode.REPAIR && !different.isEmpty()) {
      repair(different, stated.assets());
    }
    return new Result(stated.facts().size(), different.size(), 0);
  }

  private void repair(final List<CopiedFact> different, final LineageAssets assets) {
    stored.remove(replacedBy(different));
    inserts.add(different, assets);
    final List<CopiedFact> stillDifferent = different(different);
    if (!stillDifferent.isEmpty()) {
      throw new IllegalStateException(
          "The lineage tables do not hold what was just written for %d edges, the first being %s"
              .formatted(stillDifferent.size(), stillDifferent.getFirst().key()));
    }
  }

  private List<CopiedFact> different(final List<CopiedFact> stated) {
    final Map<Pair, List<StoredFact>> facts = storedByPair(stated);
    return stated.stream()
        .filter(
            fact ->
                facts.getOrDefault(fact.key().pair(), List.of()).stream()
                    .noneMatch(held -> fact.matches(held.fact())))
        .toList();
  }

  private List<Long> replacedBy(final List<CopiedFact> facts) {
    final Map<Pair, List<StoredFact>> held = storedByPair(facts);
    final List<Long> replaced = new ArrayList<>();
    for (final CopiedFact fact : facts) {
      held.getOrDefault(fact.key().pair(), List.of()).stream()
          .filter(other -> fact.key().equals(other.fact().key()))
          .map(StoredFact::edgeKey)
          .forEach(replaced::add);
    }
    return replaced;
  }

  private Map<Pair, List<StoredFact>> storedByPair(final List<CopiedFact> facts) {
    final Set<Pair> pairs = facts.stream().map(fact -> fact.key().pair()).collect(toSet());
    return stored.between(pairs).stream().collect(groupingBy(held -> held.fact().key().pair()));
  }

  /** Finds the assets that were renamed, deleted or restored while only the rows were written. */
  private Result compareNames() {
    Result total = NOTHING;
    List<StoredAsset> page = names.after(0);
    while (!page.isEmpty()) {
      final List<StoredAsset> current = page;
      total = total.plus(handle.inTransaction(transaction -> compareNames(current)));
      page = names.after(page.getLast().nodeKey());
    }
    return total;
  }

  private Result compareNames(final List<StoredAsset> page) {
    final List<Asset> renamed = names.different(page);
    if (mode == Mode.REPAIR) {
      names.store(renamed);
    }
    return new Result(0, renamed.size(), 0);
  }

  /** Finds the facts whose edge was deleted while only the rows were written. */
  private Result compareFacts() {
    Result total = NOTHING;
    List<StoredPair> page = stored.pairsAfter(0, PAIRS_PER_PAGE);
    while (!page.isEmpty()) {
      final List<StoredPair> current = page;
      total = total.plus(handle.inTransaction(transaction -> comparePairs(current)));
      page = stored.pairsAfter(page.getLast().edgeKey(), PAIRS_PER_PAGE);
    }
    return total;
  }

  private Result comparePairs(final List<StoredPair> page) {
    final Set<Pair> joined = rows.joined(page.stream().map(StoredPair::pair).collect(toSet()));
    final List<Long> gone =
        page.stream()
            .filter(edge -> !joined.contains(edge.pair()))
            .map(StoredPair::edgeKey)
            .toList();
    if (mode == Mode.REPAIR) {
      stored.remove(gone);
    }
    return new Result(0, 0, gone.size());
  }
}
