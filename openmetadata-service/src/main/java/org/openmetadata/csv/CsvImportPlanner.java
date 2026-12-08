/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.csv;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;

/**
 * Turns an uploaded CSV into the canonical CSV the {@link EntityCsv} pipeline expects, and decides
 * which rows need the pipeline at all.
 *
 * <p>The upload is matched to the expected headers by name ({@link CsvHeaderMatcher}), so column
 * order, spreadsheet-renamed headers and a leading junk row no longer abort the import. When the
 * current state of the target is available as its CSV export, the upload is joined to it on the
 * row key: a column missing from the upload keeps the stored value instead of failing the row, and
 * a row whose values all equal the stored ones is marked unchanged and skipped. A file exported,
 * edited in a few places and imported back therefore only pays the per-row cost for the edits.
 *
 * <p>A row whose key the export does not hold gets blanks for the missing columns. The importer may
 * still find an existing entity for it (a glossary term moved to another parent, a user outside the
 * importing team), which the blanks would clear, so the plan names those rows and their importer
 * fails such a row ({@link CsvImportProgressCallback#blankedColumns}).
 */
@Slf4j
public final class CsvImportPlanner {
  private static final String TABLE_COLUMN_SEARCH_TYPE = "tablecolumn";
  private static final String COLUMN_ROW_TYPE = "column";
  private static final String ENTITY_TYPE_HEADER = "entitytype";

  private CsvImportPlanner() {}

  /**
   * @param upload the file as uploaded, in any delimiter
   * @param expectedHeaders the headers the import expects, in order
   * @param currentState the target's current CSV export, or null when unavailable
   * @param skipUnchanged whether rows equal to the current state skip the pipeline
   * @param importer what the importer declares about its layout
   * @param layouts every documented layout's headers, by name ({@link CsvLayouts}); a file whose
   *     header one of them matches better than {@code expectedHeaders} is refused
   */
  public record Request(
      Path upload,
      List<String> expectedHeaders,
      CurrentState currentState,
      boolean skipUnchanged,
      Importer importer,
      Map<String, List<String>> layouts) {
    public Request {
      expectedHeaders = List.copyOf(expectedHeaders);
      layouts = Map.copyOf(layouts);
    }

    public Request(
        Path upload,
        List<String> expectedHeaders,
        CurrentState currentState,
        boolean skipUnchanged,
        Importer importer) {
      this(upload, expectedHeaders, currentState, skipUnchanged, importer, Map.of());
    }
  }

  /**
   * What an importer declares about its layout.
   *
   * @param keyHeaders the headers that identify a row, qualifiers first and the identifier last;
   *     with none, or with one the layout lacks, the import is not compared with the catalog
   * @param updatableHeadersByRowType for each row type the import updates only in part, the headers
   *     it writes to an existing entity; a matched row of that type is compared on those cells alone
   */
  public record Importer(
      List<String> keyHeaders, Map<String, Set<String>> updatableHeadersByRowType) {
    public static final Importer NOT_COMPARED = new Importer(List.of(), Map.of());

    public Importer {
      keyHeaders = List.copyOf(keyHeaders);
      updatableHeadersByRowType = Map.copyOf(updatableHeadersByRowType);
    }

    public Importer(List<String> keyHeaders) {
      this(keyHeaders, Map.of());
    }
  }

  @FunctionalInterface
  public interface CurrentState {
    String export() throws IOException;
  }

  /** How many columns the file's header names, and how many its widest row has. */
  record FileShape(int headerColumns, int columns) {}

  public static CsvImportPlan plan(Request request) throws IOException {
    CsvImportPlan plan;
    try {
      CsvRows upload = CsvRows.read(request.upload());
      List<List<String>> head = upload.head(CsvHeaderMatcher.HEADER_SEARCH_ROWS);
      CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(head, request.expectedHeaders());
      plan =
          match.isFound()
              ? planMatched(upload, request, match, head.get(match.headerRowIndex()))
              : CsvImportPlan.passThrough(rawRowsAsCsv(upload));
    } catch (CsvRows.TooWideException | CsvRows.UnclosedQuoteException e) {
      plan = CsvImportPlan.refused(e.getMessage());
    }
    return plan;
  }

  /**
   * Why the file cannot be planned as this import's: it lacks the column that identifies its rows,
   * or its header is another layout's. Null when it can.
   */
  private static String refusal(
      Request request, CsvHeaderMatcher.Match match, List<String> headerRow, List<Integer> keys) {
    List<String> headers = request.expectedHeaders();
    String refusal = null;
    if (!keys.isEmpty() && !match.hasColumn(keys.getLast())) {
      refusal =
          String.format(
              "The file has no %s column, which identifies each row.",
              headers.get(keys.getLast()).replace("*", ""));
    } else {
      refusal = otherLayout(request, match, headerRow);
    }
    return refusal;
  }

  /**
   * The layout the file was exported from, when it is not the import's own: one whose header the
   * file's is exactly (a database service's export imported into one of its databases), or one that
   * claims more of the file's columns than the import's layout does (a schema's recursive export,
   * a metric file on a glossary). Read as this import's, its rows would be written as the wrong
   * kind. A tie in columns is the import's: a partial file names few columns most layouts share.
   */
  private static String otherLayout(
      Request request, CsvHeaderMatcher.Match match, List<String> headerRow) {
    String layout = exportedLayout(request, headerRow);
    layout = layout == null ? betterLayout(request, match, headerRow) : layout;
    return layout == null
        ? null
        : String.format(
            "The file's header is %s CSV's, not this import's. Import it where it was exported"
                + " from.",
            layoutLabel(layout));
  }

  // The layout whose header the file's is exactly, when the import's own header is not it.
  private static String exportedLayout(Request request, List<String> headerRow) {
    List<String> fileHeader =
        headerRow.subList(0, Math.min(headerRow.size(), lastNonEmpty(headerRow) + 1));
    return fileHeader.equals(request.expectedHeaders())
        ? null
        : new TreeMap<>(request.layouts())
            .entrySet().stream()
                .filter(layout -> layout.getValue().equals(fileHeader))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
  }

  private static String betterLayout(
      Request request, CsvHeaderMatcher.Match match, List<String> headerRow) {
    String best = null;
    long bestClaimed = claimedColumns(match);
    for (Map.Entry<String, List<String>> layout : new TreeMap<>(request.layouts()).entrySet()) {
      long layoutClaimed =
          claimedColumns(CsvHeaderMatcher.match(List.of(headerRow), layout.getValue()));
      if (layoutClaimed > bestClaimed) {
        best = layout.getKey();
        bestClaimed = layoutClaimed;
      }
    }
    return best;
  }

  private static long claimedColumns(CsvHeaderMatcher.Match match) {
    return match.sourceColumns().stream().filter(c -> c != CsvHeaderMatcher.ABSENT).count();
  }

  // "databaseService" -> "a database service"; "entity" is the database hierarchy's layout.
  static String layoutLabel(String layout) {
    String words =
        "entity".equals(layout)
            ? "recursive database, schema or service"
            : layout.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    return ("aeiou".indexOf(words.charAt(0)) >= 0 ? "an " : "a ") + words;
  }

  private static CsvImportPlan planMatched(
      CsvRows upload, Request request, CsvHeaderMatcher.Match match, List<String> headerRow) {
    List<Integer> allKeys = keyColumns(request.expectedHeaders(), request.importer().keyHeaders());
    String refusal = refusal(request, match, headerRow, allKeys);
    return refusal == null
        ? planHeader(upload, request, match, headerRow, allKeys)
        : CsvImportPlan.refused(refusal);
  }

  private static CsvImportPlan planHeader(
      CsvRows upload,
      Request request,
      CsvHeaderMatcher.Match match,
      List<String> headerRow,
      List<Integer> allKeys) {
    List<String> headers = request.expectedHeaders();
    FileShape shape = new FileShape(lastNonEmpty(headerRow) + 1, upload.width());
    List<String> unclaimed = new ArrayList<>(match.unclaimedHeaders(headerRow));
    unclaimed.addAll(unnamedColumnsWithValues(upload, match, headerRow, shape));
    List<UploadRow> uploadRows = uploadRows(upload, match, headers, shape);
    List<Integer> keys = uploadedKeys(allKeys, headers, match);
    CurrentRows current =
        needsCurrentState(request, match) && keysPresent(match, keys)
            ? loadCurrentState(request, keys)
            : null;
    List<CsvImportPlan.Row> rows = planRows(request, match, keys, uploadRows, current);
    List<String> outputHeaders = outputHeaders(headers, match, current != null);
    boolean hasCurrent = current != null;
    return CsvImportPlan.planned(
        rows,
        outputHeaders,
        new CsvImportPlan.Settings(
            request.skipUnchanged() && hasCurrent,
            hasCurrent,
            ambiguity(headers, allKeys, keys),
            shape.headerColumns()),
        new CsvImportPlan.Columns(
            hasCurrent ? absentHeaders(headers, match) : List.of(), unclaimed));
  }

  /**
   * The columns, within the header's width, whose header cell is blank but which hold a value: a
   * spreadsheet that lost a header still carries its edits, which the import cannot place.
   */
  private static List<String> unnamedColumnsWithValues(
      CsvRows upload, CsvHeaderMatcher.Match match, List<String> headerRow, FileShape shape) {
    List<String> withValues = new ArrayList<>();
    IntStream.range(0, shape.headerColumns())
        .filter(i -> i >= headerRow.size() || headerRow.get(i).isBlank())
        .filter(i -> !match.sourceColumns().contains(i))
        .filter(i -> anyValueBelowHeader(upload, match.headerRowIndex(), i))
        .forEach(i -> withValues.add(String.format("column %d (no header)", i + 1)));
    return withValues;
  }

  private static boolean anyValueBelowHeader(CsvRows upload, int headerRowIndex, int column) {
    return IntStream.range(headerRowIndex + 1, upload.size())
        .anyMatch(row -> !upload.value(row, column).isEmpty());
  }

  private static List<String> absentHeaders(List<String> headers, CsvHeaderMatcher.Match match) {
    return IntStream.range(0, headers.size())
        .filter(i -> !match.hasColumn(i))
        .mapToObj(i -> headers.get(i).replace("*", ""))
        .toList();
  }

  /** How a row whose key the catalog holds more than once is reported, and how to fix it. */
  private static CsvImportPlan.Ambiguity ambiguity(
      List<String> headers, List<Integer> allKeys, List<Integer> uploadedKeys) {
    List<String> missing =
        allKeys.stream()
            .filter(key -> !uploadedKeys.contains(key))
            .map(key -> headers.get(key).replace("*", ""))
            .toList();
    int identifier = uploadedKeys.isEmpty() ? 0 : uploadedKeys.getLast();
    return new CsvImportPlan.Ambiguity(identifier + 1, missing);
  }

  private static boolean needsCurrentState(Request request, CsvHeaderMatcher.Match match) {
    boolean anyAbsent = match.sourceColumns().contains(CsvHeaderMatcher.ABSENT);
    return request.currentState() != null && (request.skipUnchanged() || anyAbsent);
  }

  private static boolean keysPresent(CsvHeaderMatcher.Match match, List<Integer> keys) {
    return !keys.isEmpty() && keys.stream().allMatch(match::hasColumn);
  }

  /**
   * The positions of the importer's declared key headers in the layout (entityType +
   * fullyQualifiedName for a hierarchy, parent + name for glossary terms, entityFQN + name for test
   * cases); none unless every one of them is in it, so a layout the importer did not describe is
   * never matched on a guessed key.
   */
  static List<Integer> keyColumns(List<String> headers, List<String> keyHeaders) {
    List<String> normalized = headers.stream().map(CsvHeaderMatcher::normalize).toList();
    List<Integer> keys =
        keyHeaders.stream().map(CsvHeaderMatcher::normalize).map(normalized::indexOf).toList();
    return keys.contains(-1) ? List.of() : keys;
  }

  /**
   * The keys the file carries. The last key — fullyQualifiedName or name — identifies the row and
   * must be in the file; a qualifier before it (entityType, parent) may be left out, since a key
   * the catalog holds twice matches nothing rather than a guessed row.
   */
  static List<Integer> uploadedKeys(
      List<Integer> keys, List<String> headers, CsvHeaderMatcher.Match match) {
    boolean identified = !keys.isEmpty() && match.hasColumn(keys.getLast());
    return identified ? keys.stream().filter(match::hasColumn).toList() : List.of();
  }

  /** An upload row below the header, its values in the layout's order (null where absent). */
  record UploadRow(int row, int overflow, String[] cells) {}

  /**
   * The rows below the header that hold a value in a matched column, mapped to the layout. A row
   * that holds values only in unmatched columns (a ";;;;" line, a spreadsheet's trailing blanks)
   * carries nothing the import could use.
   */
  private static List<UploadRow> uploadRows(
      CsvRows upload, CsvHeaderMatcher.Match match, List<String> headers, FileShape shape) {
    int entityType = entityTypeColumn(headers);
    List<UploadRow> rows = new ArrayList<>();
    for (int r = match.headerRowIndex() + 1; r < upload.size(); r++) {
      List<String> raw = upload.row(r);
      String[] cells = new String[headers.size()];
      boolean empty = true;
      for (int i = 0; i < cells.length; i++) {
        if (match.hasColumn(i)) {
          String value = CsvRows.valueOf(raw, match.sourceColumn(i));
          empty &= value.isEmpty();
          cells[i] = i == entityType ? rowType(value) : value;
        }
      }
      if (!empty) {
        rows.add(new UploadRow(r, overflow(raw, shape), cells));
      }
    }
    return rows;
  }

  /**
   * How many values a row has when it has more than its header names, else 0. The extra values
   * usually come from a separator inside an unquoted value; cut off, they would import as a
   * shortened value.
   */
  private static int overflow(List<String> raw, FileShape shape) {
    int overflow = 0;
    for (int i = raw.size() - 1; i >= shape.headerColumns() && overflow == 0; i--) {
      overflow = raw.get(i).isEmpty() ? 0 : i + 1;
    }
    return overflow;
  }

  // An Explore export names a column row "tableColumn"; the importers call it "column".
  private static String rowType(String value) {
    return TABLE_COLUMN_SEARCH_TYPE.equals(value.toLowerCase(Locale.ROOT))
        ? COLUMN_ROW_TYPE
        : value;
  }

  private static int entityTypeColumn(List<String> headers) {
    return headers.stream().map(CsvHeaderMatcher::normalize).toList().indexOf(ENTITY_TYPE_HEADER);
  }

  /**
   * The target's export, as the current state: its rows by key, for keys it holds once, and how
   * many entries each key it holds more than once matches. Identical rows are one entry: an export
   * lists a user once for each of its teams. A key the catalog holds twice is ambiguous: such rows
   * match nothing, and the plan fails them rather than guessing which entry, or clearing the absent
   * columns.
   */
  record CurrentRows(Map<List<String>, List<String>> byKey, Map<List<String>, Integer> ambiguous) {}

  /**
   * Loads the target's export as the current state, when it has exactly the expected headers.
   * Anything else (an export failure, a different layout) leaves the import without a current state,
   * which only costs the optimisation.
   */
  private static CurrentRows loadCurrentState(Request request, List<Integer> keys) {
    CurrentRows current = null;
    try {
      CsvRows export = CsvRows.read(request.currentState().export());
      boolean sameLayout =
          export.width() == request.expectedHeaders().size()
              && export.size() > 0
              && export.row(0).equals(request.expectedHeaders());
      if (sameLayout) {
        current = currentRows(export, keys);
      } else {
        LOG.info("CSV export layout differs from the import headers; not diffing this import");
      }
    } catch (IOException | RuntimeException e) {
      LOG.warn("Could not load the current state for a CSV import; importing every row", e);
    }
    return current;
  }

  private static CurrentRows currentRows(CsvRows export, List<Integer> keys) {
    // Padded so that "a,b" and "a,b," are one entry; the export is as wide as the layout.
    Set<List<String>> entries = new LinkedHashSet<>();
    for (int r = 1; r < export.size(); r++) {
      entries.add(padded(export.row(r), export.width()));
    }
    Map<List<String>, List<String>> byKey = new HashMap<>();
    Map<List<String>, Integer> counts = new HashMap<>();
    for (List<String> entry : entries) {
      List<String> key = keyOf(entry, keys);
      counts.merge(key, 1, Integer::sum);
      byKey.put(key, entry);
    }
    Map<List<String>, Integer> ambiguous = new HashMap<>();
    counts.forEach(
        (key, count) -> {
          if (count > 1) {
            ambiguous.put(key, count);
            byKey.remove(key);
          }
        });
    return new CurrentRows(byKey, ambiguous);
  }

  private static List<String> padded(List<String> row, int width) {
    List<String> padded = new ArrayList<>(width);
    for (int i = 0; i < width; i++) {
      padded.add(CsvRows.valueOf(row, i));
    }
    return padded;
  }

  private static List<String> keyOf(List<String> row, List<Integer> keys) {
    return keys.stream().map(row::get).toList();
  }

  private static List<String> keyOf(String[] cells, List<Integer> keys) {
    return keys.stream().map(i -> cells[i]).toList();
  }

  /**
   * Joins each upload row to the current state on its key, and decides what becomes of it: skipped
   * as unchanged, failed as ambiguous or too long, or imported with the absent columns filled from
   * the export (blanks for a row the export does not hold).
   */
  private static List<CsvImportPlan.Row> planRows(
      Request request,
      CsvHeaderMatcher.Match match,
      List<Integer> keys,
      List<UploadRow> uploadRows,
      CurrentRows current) {
    List<String> headers = request.expectedHeaders();
    int entityType = entityTypeColumn(headers);
    List<Set<String>> ignoringRowTypes =
        IntStream.range(0, headers.size()).mapToObj(i -> ignoringRowTypes(request, i)).toList();
    boolean anyAbsent = match.sourceColumns().contains(CsvHeaderMatcher.ABSENT);
    List<CsvImportPlan.Row> rows = new ArrayList<>(uploadRows.size());
    for (UploadRow upload : uploadRows) {
      List<String> key = current == null ? null : keyOf(upload.cells(), keys);
      List<String> stored = current == null ? null : current.byKey().get(key);
      int ambiguous = current == null ? 0 : current.ambiguous().getOrDefault(key, 0);
      boolean unchanged =
          stored != null
              && upload.overflow() == 0
              && unchanged(upload.cells(), stored, match, entityType, ignoringRowTypes);
      List<String> cells = new ArrayList<>();
      for (int i = 0; i < headers.size(); i++) {
        if (match.hasColumn(i)) {
          cells.add(upload.cells()[i]);
        } else if (current != null) {
          cells.add(stored == null ? "" : stored.get(i));
        }
      }
      boolean blanked = current != null && anyAbsent && stored == null;
      rows.add(
          new CsvImportPlan.Row(
              upload.row(), unchanged, ambiguous, upload.overflow(), blanked, cells));
    }
    return rows;
  }

  /**
   * Every cell the file holds equals the stored one, or belongs to a row type whose import never
   * writes it: an import that ignores a cell cannot change it, so a difference there must not send
   * the row to the pipeline.
   */
  private static boolean unchanged(
      String[] cells,
      List<String> stored,
      CsvHeaderMatcher.Match match,
      int entityType,
      List<Set<String>> ignoringRowTypes) {
    boolean unchanged = true;
    for (int i = 0; i < cells.length && unchanged; i++) {
      if (match.hasColumn(i)) {
        boolean ignored =
            entityType >= 0 && ignoringRowTypes.get(i).contains(stored.get(entityType));
        unchanged = ignored || cells[i].equals(stored.get(i));
      }
    }
    return unchanged;
  }

  // The row types whose import does not write this column.
  private static Set<String> ignoringRowTypes(Request request, int column) {
    String header = CsvHeaderMatcher.normalize(request.expectedHeaders().get(column));
    Set<String> ignoring = new HashSet<>();
    request.importer().updatableHeadersByRowType().entrySet().stream()
        .filter(rowType -> !normalizedContains(rowType.getValue(), header))
        .forEach(rowType -> ignoring.add(rowType.getKey()));
    return ignoring;
  }

  private static boolean normalizedContains(Set<String> headers, String normalizedHeader) {
    return headers.stream().map(CsvHeaderMatcher::normalize).anyMatch(normalizedHeader::equals);
  }

  private static List<String> outputHeaders(
      List<String> headers, CsvHeaderMatcher.Match match, boolean hasCurrent) {
    return IntStream.range(0, headers.size())
        .filter(i -> hasCurrent || match.hasColumn(i))
        .mapToObj(headers::get)
        .toList();
  }

  /**
   * An upload whose header matched nothing is re-emitted as comma-separated CSV, unmapped, so the
   * pipeline's header check reports the columns it actually found rather than one long field.
   */
  private static String rawRowsAsCsv(CsvRows upload) throws IOException {
    int width = upload.size() == 0 ? 0 : lastNonEmpty(upload.row(0)) + 1;
    List<List<String>> rows = IntStream.range(0, upload.size()).mapToObj(upload::row).toList();
    return CsvImportPlan.writeCsv(rows, null, width);
  }

  private static int lastNonEmpty(List<String> row) {
    int last = row.size() - 1;
    while (last > 0 && row.get(last).isEmpty()) {
      last--;
    }
    return last;
  }
}
