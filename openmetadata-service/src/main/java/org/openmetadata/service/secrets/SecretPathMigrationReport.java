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

package org.openmetadata.service.secrets;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.openmetadata.service.secrets.SecretsManagerUpdateExtension.PathMigration;

/**
 * What a {@code migrate-secret-paths} run found and did. It names entities and secret ids only, never
 * a secret value, and keeps at most {@value #MAX_DETAILS} problem rows.
 */
public final class SecretPathMigrationReport {
  public static final int EXIT_DONE = 0;
  public static final int EXIT_PENDING = 3;
  static final int MAX_DETAILS = 200;

  /** Renders a table of rows, as {@code OpenMetadataOperations.printToAsciiTable} does. */
  @FunctionalInterface
  public interface TablePrinter {
    void print(List<String> columns, List<List<String>> rows, String emptyText);
  }

  /** Per entity type counts, in the order the summary prints them. */
  enum Count {
    TO_MOVE("To move"),
    MOVED("Moved"),
    REPOINTED("Re-pointed"),
    REMAINING("Still at old ids"),
    MISSING("Missing"),
    UNREADABLE("Unreadable"),
    CHANGED("Changed during run"),
    FAILED("Failed"),
    UNTYPED("Outside the schema"),
    SHARED_KEPT("Shared, kept"),
    CACHE_KEPT("Cache not cleared");

    private final String column;

    Count(String column) {
      this.column = column;
    }
  }

  /** What became of an old copy {@code --delete-old} considered. */
  enum Deletion {
    DELETED,
    KEPT_REFERENCED,
    KEPT_TARGET_UNREADABLE,
    KEPT_SCAN_INCOMPLETE,
    FAILED
  }

  private static final Set<Count> PENDING_COUNTS =
      EnumSet.of(
          Count.TO_MOVE,
          Count.REMAINING,
          Count.MISSING,
          Count.UNREADABLE,
          Count.CHANGED,
          Count.FAILED,
          Count.UNTYPED,
          Count.CACHE_KEPT);

  record Detail(String entityType, String entity, String secret, String problem) {}

  private final String oldPrefix;
  private final String currentPrefix;
  private final boolean applied;
  private final Map<String, EnumMap<Count, Integer>> counts = new TreeMap<>();
  private final List<Detail> details = new ArrayList<>();
  private final Map<String, PathMigration> extensions = new TreeMap<>();
  private final EnumMap<Deletion, Integer> deletions = new EnumMap<>(Deletion.class);
  private int omittedDetails;
  private String serverConnectionFailure;

  SecretPathMigrationReport(String oldPrefix, String currentPrefix, boolean applied) {
    this.oldPrefix = oldPrefix;
    this.currentPrefix = currentPrefix;
    this.applied = applied;
  }

  void count(String entityType, Count count, int amount) {
    counts
        .computeIfAbsent(entityType, unused -> new EnumMap<>(Count.class))
        .merge(count, amount, Integer::sum);
  }

  void problem(String entityType, String entity, String secret, Count count) {
    count(entityType, count, 1);
    detail(new Detail(entityType, entity, secret, count.column));
  }

  void extension(String name, PathMigration outcome) {
    extensions.put(name, outcome);
  }

  void deletion(String secret, Deletion outcome) {
    deletions.merge(outcome, 1, Integer::sum);
    if (outcome != Deletion.DELETED) {
      detail(new Detail("", "", secret, outcome.name()));
    }
  }

  void serverConnectionFailed(String reason) {
    serverConnectionFailure = reason;
  }

  int total(Count count) {
    return counts.values().stream().mapToInt(perType -> perType.getOrDefault(count, 0)).sum();
  }

  int deletions(Deletion outcome) {
    return deletions.getOrDefault(outcome, 0);
  }

  /** {@link #EXIT_DONE} when nothing this deployment wrote is left under the old namespace. */
  public int exitCode() {
    return isPending() ? EXIT_PENDING : EXIT_DONE;
  }

  public void print(PrintStream out, TablePrinter printer) {
    out.println(header());
    printer.print(summaryColumns(), summaryRows(), "No credential refers to the old namespace.");
    printer.print(
        List.of("Entity type", "Entity", "Secret", "Problem"), detailRows(), "No problems.");
    printExtensionsAndDeletions(out, printer);
    out.println(footer());
  }

  private boolean isPending() {
    boolean pendingCount =
        PENDING_COUNTS.stream().anyMatch(count -> total(count) > 0)
            || (!applied && total(Count.REPOINTED) > 0);
    boolean pendingExtension =
        extensions.values().stream().anyMatch(outcome -> outcome != PathMigration.DONE);
    return pendingCount
        || pendingExtension
        || serverConnectionFailure != null
        || deletions(Deletion.FAILED) > 0;
  }

  private void detail(Detail detail) {
    if (details.size() < MAX_DETAILS) {
      details.add(detail);
    } else {
      omittedDetails++;
    }
  }

  private String header() {
    return String.format(
        "%s secrets this deployment wrote under [%s] to [%s].",
        applied ? "Moved" : "Report only, nothing was changed. Would move",
        oldPrefix,
        currentPrefix);
  }

  private String footer() {
    String omitted =
        omittedDetails > 0
            ? String.format("%d more problems are not listed. ", omittedDetails)
            : "";
    String connection =
        serverConnectionFailure == null
            ? ""
            : "The server connection secrets were not written: " + serverConnectionFailure + ". ";
    return omitted + connection + (isPending() ? "Work is left; see above." : "Nothing is left.");
  }

  private static List<String> summaryColumns() {
    return Stream.concat(Stream.of("Entity type"), Arrays.stream(Count.values()).map(c -> c.column))
        .toList();
  }

  private List<List<String>> summaryRows() {
    return counts.entrySet().stream()
        .map(
            perType ->
                Stream.concat(
                        Stream.of(perType.getKey()),
                        Arrays.stream(Count.values())
                            .map(
                                count -> String.valueOf(perType.getValue().getOrDefault(count, 0))))
                    .toList())
        .toList();
  }

  private List<List<String>> detailRows() {
    return details.stream()
        .map(
            detail ->
                List.of(detail.entityType(), detail.entity(), detail.secret(), detail.problem()))
        .toList();
  }

  private void printExtensionsAndDeletions(PrintStream out, TablePrinter printer) {
    if (!extensions.isEmpty()) {
      printer.print(
          List.of("Extension", "Outcome"),
          extensions.entrySet().stream()
              .map(entry -> List.of(entry.getKey(), entry.getValue().name()))
              .toList(),
          "");
    }
    if (!deletions.isEmpty()) {
      out.println("Old copies considered for deletion: " + deletions);
    }
  }
}
