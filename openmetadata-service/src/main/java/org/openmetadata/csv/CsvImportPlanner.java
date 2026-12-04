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
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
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
  static final String UPLOAD_RAW = "upload_raw";
  static final String UPLOAD = "upload";
  static final String CURRENT_RAW = "current_raw";
  static final String CURRENT = "current_state";
  static final String PLAN = "plan";
  static final String ROW = "__row";
  static final String UNCHANGED = "__unchanged";
  static final String AMBIGUOUS = "__ambiguous";
  static final String OVERFLOW = "__overflow";
  static final String BLANKED = "__blanked";
  private static final String AMBIGUOUS_KEYS = "ambiguous_keys";
  private static final String MATCHED = "__matched";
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

  public static CsvImportPlan plan(DuckDbCsv duckDb, Request request)
      throws IOException, SQLException {
    CsvImportPlan plan;
    try {
      int columns = duckDb.loadCsv(UPLOAD_RAW, request.upload());
      List<List<String>> head = duckDb.head(UPLOAD_RAW, CsvHeaderMatcher.HEADER_SEARCH_ROWS);
      CsvHeaderMatcher.Match match = CsvHeaderMatcher.match(head, request.expectedHeaders());
      plan =
          match.isFound()
              ? planMatched(duckDb, request, match, head.get(match.headerRowIndex()), columns)
              : CsvImportPlan.passThrough(duckDb, rawRowsAsCsv(duckDb));
    } catch (DuckDbCsv.TooWideException e) {
      plan = CsvImportPlan.refused(duckDb, e.getMessage());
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
      DuckDbCsv duckDb,
      Request request,
      CsvHeaderMatcher.Match match,
      List<String> headerRow,
      int columns)
      throws IOException, SQLException {
    List<Integer> allKeys = keyColumns(request.expectedHeaders(), request.importer().keyHeaders());
    String refusal = refusal(request, match, headerRow, allKeys);
    return refusal == null
        ? planHeader(duckDb, request, match, headerRow, columns, allKeys)
        : CsvImportPlan.refused(duckDb, refusal);
  }

  private static CsvImportPlan planHeader(
      DuckDbCsv duckDb,
      Request request,
      CsvHeaderMatcher.Match match,
      List<String> headerRow,
      int columns,
      List<Integer> allKeys)
      throws IOException, SQLException {
    List<String> headers = request.expectedHeaders();
    FileShape shape = new FileShape(lastNonEmpty(headerRow) + 1, columns);
    List<String> unclaimed = new ArrayList<>(match.unclaimedHeaders(headerRow));
    unclaimed.addAll(unnamedColumnsWithValues(duckDb, match, headerRow, shape));
    duckDb.execute(createUploadSql(match, headers, shape));
    List<Integer> keys = uploadedKeys(allKeys, headers, match);
    boolean hasCurrent =
        needsCurrentState(request, match)
            && keysPresent(match, keys)
            && loadCurrentState(duckDb, request, keys);
    duckDb.execute(createPlanSql(request, match, keys, hasCurrent));
    List<String> outputHeaders = outputHeaders(headers, match, hasCurrent);
    return CsvImportPlan.planned(
        duckDb,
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
      DuckDbCsv duckDb, CsvHeaderMatcher.Match match, List<String> headerRow, FileShape shape)
      throws SQLException, IOException {
    List<Integer> unnamed =
        IntStream.range(0, shape.headerColumns())
            .filter(i -> i >= headerRow.size() || headerRow.get(i).isBlank())
            .filter(i -> !match.sourceColumns().contains(i))
            .boxed()
            .toList();
    List<String> withValues = new ArrayList<>();
    if (!unnamed.isEmpty()) {
      String flags =
          unnamed.stream()
              .map(i -> "bool_or(COALESCE(column" + i + ", '') <> '')")
              .collect(Collectors.joining(", "));
      duckDb.forEachRow(
          String.format(
              "SELECT %s FROM %s WHERE rowid > %d", flags, UPLOAD_RAW, match.headerRowIndex()),
          row -> {
            for (int i = 0; i < unnamed.size(); i++) {
              if (Boolean.parseBoolean(row.get(i))) {
                withValues.add(String.format("column %d (no header)", unnamed.get(i) + 1));
              }
            }
          });
    }
    return withValues;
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

  private static String createUploadSql(
      CsvHeaderMatcher.Match match, List<String> headers, FileShape shape) {
    List<String> columns = new ArrayList<>();
    List<String> emptyChecks = new ArrayList<>();
    for (int i = 0; i < match.sourceColumns().size(); i++) {
      if (match.hasColumn(i)) {
        String source = "COALESCE(column" + match.sourceColumn(i) + ", '')";
        columns.add(uploadValue(source, headers.get(i)) + " AS c" + i);
        emptyChecks.add(source + " = ''");
      } else {
        columns.add("CAST(NULL AS VARCHAR) AS c" + i);
      }
    }
    return String.format(
        "CREATE TABLE %s AS SELECT rowid AS %s, %s AS %s, %s FROM %s "
            + "WHERE rowid > %d AND NOT (%s)",
        UPLOAD,
        ROW,
        overflowSql(shape),
        OVERFLOW,
        String.join(", ", columns),
        UPLOAD_RAW,
        match.headerRowIndex(),
        String.join(" AND ", emptyChecks));
  }

  /**
   * How many values a row has when it has more than its header names, else 0. The extra values
   * usually come from a separator inside an unquoted value; cut off, they would import as a
   * shortened value.
   */
  private static String overflowSql(FileShape shape) {
    String cases =
        IntStream.iterate(shape.columns() - 1, i -> i >= shape.headerColumns(), i -> i - 1)
            .mapToObj(i -> String.format("WHEN COALESCE(column%d, '') <> '' THEN %d", i, i + 1))
            .collect(Collectors.joining(" "));
    return cases.isEmpty() ? "0" : "CASE " + cases + " ELSE 0 END";
  }

  // An Explore export names a column row "tableColumn"; the importers call it "column".
  private static String uploadValue(String source, String header) {
    return ENTITY_TYPE_HEADER.equals(CsvHeaderMatcher.normalize(header))
        ? String.format(
            "CASE WHEN lower(%s) = '%s' THEN '%s' ELSE %s END",
            source, TABLE_COLUMN_SEARCH_TYPE, COLUMN_ROW_TYPE, source)
        : source;
  }

  /**
   * Loads the target's export as the current state, when it has exactly the expected headers.
   * Anything else (an export failure, a different layout) leaves the import without a current state,
   * which only costs the optimisation.
   */
  private static boolean loadCurrentState(DuckDbCsv duckDb, Request request, List<Integer> keys)
      throws SQLException {
    boolean loaded = false;
    try {
      Path file = duckDb.newFile(CURRENT_RAW);
      duckDb.writeFile(file, request.currentState().export());
      int width = duckDb.loadCsv(CURRENT_RAW, file);
      List<List<String>> header = duckDb.head(CURRENT_RAW, 1);
      boolean sameLayout =
          width == request.expectedHeaders().size()
              && !header.isEmpty()
              && header.getFirst().equals(request.expectedHeaders());
      if (sameLayout) {
        duckDb.execute(createCurrentSql(width, keys));
        duckDb.execute(createAmbiguousKeysSql(keys));
        loaded = true;
      } else {
        LOG.info("CSV export layout differs from the import headers; not diffing this import");
      }
    } catch (IOException | SQLException | RuntimeException e) {
      LOG.warn("Could not load the current state for a CSV import; importing every row", e);
    }
    return loaded;
  }

  private static String createCurrentSql(int width, List<Integer> keys) {
    String columns =
        IntStream.range(0, width)
            .mapToObj(i -> "COALESCE(column" + i + ", '') AS c" + i)
            .collect(Collectors.joining(", "));
    String partition =
        keys.stream().map(i -> "COALESCE(column" + i + ", '')").collect(Collectors.joining(", "));
    // A key the catalog holds twice is ambiguous: such rows match nothing here, and the plan fails
    // them (createAmbiguousKeysSql) rather than guessing which entry, or clearing the absent
    // columns.
    // Identical rows are one entry: an export lists a user once for each of its teams.
    return String.format(
        "CREATE TABLE %s AS SELECT 1 AS %s, %s FROM (SELECT DISTINCT * FROM %s WHERE rowid > 0) "
            + "QUALIFY count(*) OVER (PARTITION BY %s) = 1",
        CURRENT, MATCHED, columns, CURRENT_RAW, partition);
  }

  // The keys the catalog holds more than once, with how many entries each matches.
  private static String createAmbiguousKeysSql(List<Integer> keys) {
    String columns =
        keys.stream()
            .map(i -> "COALESCE(column" + i + ", '') AS c" + i)
            .collect(Collectors.joining(", "));
    return String.format(
        "CREATE TABLE %s AS SELECT %s, count(*) AS n FROM (SELECT DISTINCT * FROM %s WHERE rowid > 0)"
            + " GROUP BY ALL HAVING count(*) > 1",
        AMBIGUOUS_KEYS, columns, CURRENT_RAW);
  }

  private static String createPlanSql(
      Request request, CsvHeaderMatcher.Match match, List<Integer> keys, boolean hasCurrent) {
    List<String> columns = new ArrayList<>();
    List<String> equalities = new ArrayList<>();
    for (int i = 0; i < match.sourceColumns().size(); i++) {
      if (match.hasColumn(i)) {
        columns.add("u.c" + i + " AS c" + i);
        equalities.add(cellUnchanged(request, i));
      } else if (hasCurrent) {
        columns.add("COALESCE(cur.c" + i + ", '') AS c" + i);
      }
    }
    String unchanged =
        hasCurrent
            ? String.format(
                "(cur.%s IS NOT NULL AND u.%s = 0 AND %s)",
                MATCHED, OVERFLOW, String.join(" AND ", equalities))
            : "false";
    String join =
        hasCurrent
            ? joinOnKeys(CURRENT, "cur", keys) + joinOnKeys(AMBIGUOUS_KEYS, "amb", keys)
            : "";
    String ambiguous = hasCurrent ? "COALESCE(amb.n, 0)" : "0";
    // Blanks fill the absent columns of a row the export does not hold.
    boolean anyAbsent = match.sourceColumns().contains(CsvHeaderMatcher.ABSENT);
    String blanked = hasCurrent && anyAbsent ? "(cur." + MATCHED + " IS NULL)" : "false";
    return String.format(
        "CREATE TABLE %s AS SELECT u.%s AS %s, %s AS %s, %s AS %s, u.%s AS %s, %s AS %s, %s"
            + " FROM %s u%s",
        PLAN,
        ROW,
        ROW,
        unchanged,
        UNCHANGED,
        ambiguous,
        AMBIGUOUS,
        OVERFLOW,
        OVERFLOW,
        blanked,
        BLANKED,
        String.join(", ", columns),
        UPLOAD,
        join);
  }

  private static String joinOnKeys(String table, String alias, List<Integer> keys) {
    return String.format(
        " LEFT JOIN %s %s ON %s",
        table,
        alias,
        keys.stream()
            .map(i -> "u.c" + i + " = " + alias + ".c" + i)
            .collect(Collectors.joining(" AND ")));
  }

  /**
   * A cell equals the stored one, or belongs to a row type whose import never writes it: an import
   * that ignores a cell cannot change it, so a difference there must not send the row to the
   * pipeline.
   */
  private static String cellUnchanged(Request request, int column) {
    List<String> headers = request.expectedHeaders();
    String header = CsvHeaderMatcher.normalize(headers.get(column));
    int entityType =
        headers.stream().map(CsvHeaderMatcher::normalize).toList().indexOf(ENTITY_TYPE_HEADER);
    List<String> ignoringRowTypes =
        request.importer().updatableHeadersByRowType().entrySet().stream()
            .filter(rowType -> !normalizedContains(rowType.getValue(), header))
            .map(Map.Entry::getKey)
            .sorted()
            .toList();
    String equal = "u.c" + column + " = cur.c" + column;
    return entityType < 0 || ignoringRowTypes.isEmpty()
        ? equal
        : String.format("(cur.c%d IN (%s) OR %s)", entityType, sqlList(ignoringRowTypes), equal);
  }

  private static boolean normalizedContains(Set<String> headers, String normalizedHeader) {
    return headers.stream().map(CsvHeaderMatcher::normalize).anyMatch(normalizedHeader::equals);
  }

  private static String sqlList(List<String> values) {
    return values.stream()
        .map(value -> "'" + value.replace("'", "''") + "'")
        .collect(Collectors.joining(", "));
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
  private static String rawRowsAsCsv(DuckDbCsv duckDb) throws SQLException, IOException {
    List<List<String>> header = duckDb.head(UPLOAD_RAW, 1);
    int width = header.isEmpty() ? 0 : lastNonEmpty(header.getFirst()) + 1;
    return CsvImportPlan.writeCsv(
        duckDb, "SELECT * FROM " + UPLOAD_RAW + " ORDER BY rowid", null, width);
  }

  private static int lastNonEmpty(List<String> row) {
    int last = row.size() - 1;
    while (last > 0 && row.get(last).isEmpty()) {
      last--;
    }
    return last;
  }
}
